package io.github.dobbylee.cherryk.application.auth

import com.zaxxer.hikari.HikariDataSource
import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.usage.UsageFeature
import io.github.dobbylee.cherryk.application.usage.UsageReservationStore
import io.github.dobbylee.cherryk.application.usage.UsageReserveOutcome
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.dao.DataAccessException
import org.springframework.jdbc.UncategorizedSQLException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.sql.SQLException
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Overlaps real transactions. One side is held open at a chosen store call, the
 * test waits until PostgreSQL reports the other side as blocked, and only then
 * lets the first one continue.
 */
@SpringBootTest
class AuthSessionConcurrencyIntegrationTest(
    @Autowired private val jdbcClient: JdbcClient,
    @Autowired private val transactionManager: PlatformTransactionManager,
    @Autowired private val usageStore: UsageReservationStore,
    @Autowired dataSource: HikariDataSource,
) : PostgreSqlIntegrationTest() {
    private val auth = AuthSessionFixture(jdbcClient, transactionManager)
    private val locks = LockObserver(dataSource)
    private val executor = Executors.newCachedThreadPool()
    private val pause = PausePoint()
    private val poolSize = dataSource.maximumPoolSize

    @BeforeEach
    fun clearAuthTables() = auth.clearAuthTables()

    @AfterEach
    fun stopThreads() {
        pause.release()
        executor.shutdownNow()
        assertTrue(executor.awaitTermination(TIMEOUT.seconds, TimeUnit.SECONDS))
    }

    @Test
    fun `the same token sent many times at once rotates once`() {
        val signedIn = auth.signIn(auth.createUser())
        val first = async { refresh(pause.after(auth.store, AuthSessionStore::lockSession), signedIn) }
        pause.awaitReached()
        val others = List(poolSize - 1) { async { refresh(auth.store, signedIn) } }
        locks.awaitBlocked(others.size)
        pause.release()

        val rotated = assertIs<RefreshResult.Rotated>(first.result())
        others.forEach { other ->
            val repeated = assertIs<RefreshResult.Repeated>(other.result())
            assertEquals(rotated.refreshToken.encode(), repeated.refreshToken.encode())
            assertEquals(signedIn.session, repeated.session)
        }
        assertEquals(2, auth.tokens(signedIn.session.sessionId))
        assertEquals(1, auth.sessions(signedIn.session.userId))
    }

    @Test
    fun `sign out waits for a running refresh and still ends the session`() {
        val signedIn = auth.signIn(auth.createUser())
        val refresh = async { refresh(pause.after(auth.store, AuthSessionStore::lockSession), signedIn) }
        pause.awaitReached()
        val signOut = async { auth.service.signOut(signedIn.refreshToken, null) }
        locks.awaitBlocked(1)
        pause.release()

        val rotated = assertIs<RefreshResult.Rotated>(refresh.result())
        assertTrue(signOut.result())
        assertEquals(0, auth.sessions(signedIn.session.userId))
        assertEquals(
            RefreshResult.Unknown,
            auth.service.refresh(rotated.refreshToken, AuthSessionFixture.CHROME),
        )
    }

    @Test
    fun `a refresh that waited for a sign out finds no session`() {
        val signedIn = auth.signIn(auth.createUser())
        val signOut =
            async {
                auth
                    .service(pause.after(auth.store, AuthSessionStore::lockSession))
                    .signOut(signedIn.refreshToken, null)
            }
        pause.awaitReached()
        val refresh = async { refresh(auth.store, signedIn) }
        locks.awaitBlocked(1)
        pause.release()

        assertTrue(signOut.result())
        assertEquals(RefreshResult.Unknown, refresh.result())
        assertEquals(listOf("signed_in", "signed_out"), auth.events(signedIn.session.userId))
    }

    /** What an account deletion can overlap with, and its result when it runs first or second. */
    enum class Competitor(
        val whenFirst: Any,
        val whenSecond: Any,
    ) {
        SIGN_OUT(true, false),
        REVOKE(true, false),
        ROTATION(RefreshResult.Rotated::class, RefreshResult.Unknown::class),
        REUSE(RefreshResult.Reused::class, RefreshResult.Unknown::class),
        SIGN_IN_AGAIN(SignInResult.SignedIn::class, SignInResult.UserMissing::class),
    }

    @ParameterizedTest
    @EnumSource(Competitor::class)
    fun `account deletion waits for a running session change without a deadlock`(competitor: Competitor) {
        val signedIn = signedInFor(competitor)
        val deletionAttempts = AtomicInteger()
        val competing = async { run(competitor, pause.after(auth.store, AuthSessionStore::lockSession), signedIn) }
        pause.awaitReached()
        val deletion = async { auth.deletion(countingUserLocks(deletionAttempts)).delete(signedIn.session.userId) }
        locks.awaitBlocked(1)
        pause.release()

        assertEquals(competitor.whenFirst, competing.result())
        assertTrue(deletion.result())
        // A second attempt would mean that the two sides deadlocked.
        assertEquals(1, deletionAttempts.get())
        assertNothingLeft(signedIn)
    }

    @ParameterizedTest
    @EnumSource(Competitor::class)
    fun `a session change that waited for an account deletion changes nothing`(competitor: Competitor) {
        val signedIn = signedInFor(competitor)
        val deletionAttempts = AtomicInteger()
        val deletion =
            async {
                auth
                    .deletion(pause.after(countingUserLocks(deletionAttempts), AuthSessionStore::lockUser))
                    .delete(signedIn.session.userId)
            }
        pause.awaitReached()
        val competing = async { run(competitor, auth.store, signedIn) }
        locks.awaitBlocked(1)
        pause.release()

        assertTrue(deletion.result())
        assertEquals(competitor.whenSecond, competing.result())
        assertEquals(1, deletionAttempts.get())
        assertNothingLeft(signedIn)
    }

    @Test
    fun `account deletion retries after a real deadlock with a usage reservation`() {
        val signedIn = auth.signIn(auth.createUser())
        val userId = signedIn.session.userId
        val subject = auth.createIdentityWithSpringSession(userId)
        val bystander = auth.signIn(auth.createUser())
        // The user's counter exists, so reserving locks it before the user row.
        assertIs<UsageReserveOutcome.Reserved>(reserveUsage(userId))

        val deletionAttempts = AtomicInteger()
        val deletion =
            async {
                auth
                    .deletion(pause.after(countingUserLocks(deletionAttempts), AuthSessionStore::lockUser))
                    .delete(userId)
            }
        pause.awaitReached()
        val reservation =
            async {
                TransactionTemplate(transactionManager).execute {
                    // PostgreSQL then always aborts the deletion, never this side.
                    jdbcClient.sql("SET LOCAL deadlock_timeout = '1h'").update()
                    reserveUsage(userId)
                }
            }
        locks.awaitBlocked(1)
        pause.release()

        assertIs<UsageReserveOutcome.Reserved>(reservation.result())
        assertTrue(deletion.result())
        assertEquals(2, deletionAttempts.get())
        assertNothingLeft(signedIn)
        assertEquals(0, auth.springSessions(subject))
        assertEquals(0, auth.count("SELECT count(*) FROM usage_counters WHERE user_id = :value", userId))
        assertEquals(0, auth.count("SELECT count(*) FROM usage_reservations WHERE user_id = :value", userId))
        assertEquals(1, auth.sessions(bystander.session.userId))
    }

    @Test
    fun `account deletion retries a deadlock twice and nothing else`() {
        val userId = auth.createUser()
        val attempts = AtomicInteger()

        fun deletionFailing(
            times: Int,
            sqlState: String,
        ) = auth.deletion(
            auth.store.afterEach { name ->
                if (name == AuthSessionStore::deleteUser.name && attempts.incrementAndGet() <= times) {
                    throw UncategorizedSQLException("delete", null, SQLException("simulated", sqlState))
                }
            },
        )

        assertFailsWith<DataAccessException> { deletionFailing(times = 3, sqlState = "40P01").delete(userId) }
        assertEquals(3, attempts.getAndSet(0))
        assertFailsWith<DataAccessException> { deletionFailing(times = 1, sqlState = "40001").delete(userId) }
        assertEquals(1, attempts.getAndSet(0))
        assertEquals(1, auth.users(userId))

        assertTrue(deletionFailing(times = 2, sqlState = "40P01").delete(userId))
        assertEquals(3, attempts.get())
        assertEquals(0, auth.users(userId))
        assertFalse(auth.deletion().delete(userId))
    }

    @Test
    fun `cleanup skips a session that a refresh is extending`() {
        val signedIn = auth.signIn(auth.createUser())
        auth.clock.advance(Duration.ofDays(90).minusSeconds(1))
        val refresh = async { refresh(pause.after(auth.store, AuthSessionStore::recordUserSeen), signedIn) }
        pause.awaitReached()

        // The extension is not committed, so cleanup still sees an expired row.
        val later = Clock.fixed(auth.clock.instant() + Duration.ofSeconds(2), ZoneOffset.UTC)
        val cleaned = async { auth.cleanup(clock = later).run() }.result()
        assertEquals(0, cleaned.expiredSessions)
        assertFalse(refresh.isDone)
        pause.release()

        assertIs<RefreshResult.Rotated>(refresh.result())
        assertEquals(1, auth.sessions(signedIn.session.userId))
    }

    @Test
    fun `cleanup skips locked tokens and events and deletes them on the next run`() {
        val signedIn = auth.signIn(auth.createUser())
        assertIs<RefreshResult.Rotated>(refresh(auth.store, signedIn))
        auth.clock.advance(Duration.ofDays(89))

        TransactionTemplate(transactionManager).executeWithoutResult {
            jdbcClient.sql("SELECT id FROM auth_refresh_tokens FOR UPDATE").query().listOfRows()
            jdbcClient.sql("SELECT id FROM auth_events FOR UPDATE").query().listOfRows()
            assertEquals(AuthRecordCleanupResult(0, 0, 0), async { auth.cleanup().run() }.result())
        }

        assertEquals(AuthRecordCleanupResult(0, 1, 1), auth.cleanup().run())
    }

    @Test
    fun `a refresh that waited for cleanup finds no session`() {
        val signedIn = auth.signIn(auth.createUser())
        auth.clock.advance(Duration.ofDays(90))
        val cleanup =
            async { auth.cleanup(pause.after(auth.store, AuthSessionStore::deleteExpiredSessions)).run() }
        pause.awaitReached()
        val refresh = async { refresh(auth.store, signedIn) }
        locks.awaitBlocked(1)
        pause.release()

        assertEquals(1, cleanup.result().expiredSessions)
        assertEquals(RefreshResult.Unknown, refresh.result())
    }

    private fun signedInFor(competitor: Competitor): SignInResult.SignedIn {
        val signedIn = auth.signIn(auth.createUser())
        if (competitor == Competitor.REUSE) {
            assertIs<RefreshResult.Rotated>(refresh(auth.store, signedIn))
            auth.clock.advance(Duration.ofSeconds(11))
        }
        return signedIn
    }

    /** Returns the plain result, or its type when it carries a token. */
    private fun run(
        competitor: Competitor,
        store: AuthSessionStore,
        signedIn: SignInResult.SignedIn,
    ): Any {
        val service = auth.service(store)
        return when (competitor) {
            Competitor.SIGN_OUT -> service.signOut(signedIn.refreshToken, null)
            Competitor.REVOKE -> service.revoke(signedIn.session.userId, signedIn.session.sessionId)
            Competitor.ROTATION, Competitor.REUSE -> refresh(store, signedIn)::class
            Competitor.SIGN_IN_AGAIN ->
                service.signIn(
                    signedIn.session.userId,
                    AuthSessionFixture.LEARNER,
                    AuthSessionFixture.CHROME,
                    signedIn.refreshToken,
                )::class
        }
    }

    private fun refresh(
        store: AuthSessionStore,
        signedIn: SignInResult.SignedIn,
    ): RefreshResult = auth.service(store).refresh(signedIn.refreshToken, AuthSessionFixture.CHROME)

    private fun countingUserLocks(attempts: AtomicInteger): AuthSessionStore =
        auth.store.afterEach { name ->
            if (name == AuthSessionStore::lockUser.name) {
                attempts.incrementAndGet()
            }
        }

    private fun assertNothingLeft(signedIn: SignInResult.SignedIn) {
        assertEquals(0, auth.users(signedIn.session.userId))
        assertEquals(0, auth.sessions(signedIn.session.userId))
        assertEquals(0, auth.tokens(signedIn.session.sessionId))
        assertEquals(emptyList(), auth.events(signedIn.session.userId))
    }

    private fun reserveUsage(userId: Long): UsageReserveOutcome =
        usageStore.tryReserve(
            userId = userId,
            usageDate = LocalDate.parse("2032-05-01"),
            feature = UsageFeature.CORRECTION,
            units = 1,
            limit = 10,
            globalLimit = 1_000_000,
            now = auth.clock.instant(),
        )

    private fun <T> async(block: () -> T): Future<T> = executor.submit<T> { block() }

    private fun <T> Future<T>.result(): T = get(TIMEOUT.seconds, TimeUnit.SECONDS)
}
