package io.github.dobbylee.cherryk.application.auth

import com.zaxxer.hikari.HikariDataSource
import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.account.AccountProfileService
import io.github.dobbylee.cherryk.application.account.AccountProfileStore
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.github.dobbylee.cherryk.learning.api.ActivityDates
import io.github.dobbylee.cherryk.infrastructure.persistence.auth.JdbcAuthSessionStore.Companion.LEARNING_RECORD_TABLES
import io.github.dobbylee.cherryk.support.FullAccount
import io.github.dobbylee.cherryk.support.UserOwnedTables
import io.github.dobbylee.cherryk.support.deleteFullAccounts
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@SpringBootTest
class UnfinishedAccountCleanupIntegrationTest(
    @Autowired private val jdbcClient: JdbcClient,
    @Autowired private val transactionManager: PlatformTransactionManager,
    @Autowired private val identityStore: OidcIdentityStore,
    @Autowired private val profileStore: AccountProfileStore,
    @Autowired private val activityDates: ActivityDates,
    @Autowired dataSource: HikariDataSource,
) : PostgreSqlIntegrationTest() {
    private val auth = AuthSessionFixture(jdbcClient, transactionManager)
    private val clock = auth.clock
    private val profiles = AccountProfileService(profileStore, activityDates, clock, transactionManager)
    private val transactions = TransactionTemplate(transactionManager)
    private val locks = LockObserver(dataSource)
    private val pause = PausePoint()
    private val executor = Executors.newCachedThreadPool()

    /** Without events, no account that another test left behind qualifies. */
    @BeforeEach
    fun clearAuthTables() = auth.clearAuthTables()

    @AfterEach
    fun cleanUp() {
        pause.release()
        executor.shutdownNow()
        assertTrue(executor.awaitTermination(TIMEOUT.seconds, TimeUnit.SECONDS))
        jdbcClient.deleteFullAccounts()
        jdbcClient
            .sql("DELETE FROM users WHERE id IN (SELECT user_id FROM user_identities WHERE subject LIKE '$SUBJECT_PREFIX%')")
            .update()
    }

    @Test
    fun `an account that was never set up is deleted after exactly 24 hours without activity`() {
        val account = signUp()
        FullAccount(jdbcClient, account.userId).addOldSession()
        clock.advance(Duration.ofHours(24) - MICROSECOND)
        assertEquals(0, cleanup())
        val newer = signUp()

        clock.advance(MICROSECOND)
        assertEquals(1, cleanup())

        assertEquals(0, auth.users(account.userId))
        assertEquals(0, auth.sessions(account.userId))
        assertEquals(emptyList(), auth.events(account.userId))
        assertEquals(0, auth.springSessions(account.subject))
        assertEquals(1, auth.users(newer.userId))
    }

    @Test
    fun `signing out does not keep an account that was never set up`() {
        val account = signUp()
        assertTrue(auth.service.signOut(account.signedIn.refreshToken, null))
        clock.advance(Duration.ofHours(24))

        assertEquals(1, cleanup())
        assertEquals(0, auth.users(account.userId))
    }

    @Test
    fun `an account that was set up or used in the last 24 hours stays`() {
        val changes =
            mapOf<String, (Account) -> Unit>(
                "age confirmed" to { profiles.completeOnboarding(it.userId, UserLevel.BEGINNER, "Europe/Paris") },
                "refreshed" to { assertIs<RefreshResult.Rotated>(refresh(it)) },
                "signed in again" to { resolve(it.subject) },
            )
        val accounts = changes.mapValues { signUp() }
        clock.advance(MICROSECOND)
        accounts.forEach { (change, account) -> changes.getValue(change)(account) }
        clock.advance(Duration.ofHours(24) - MICROSECOND)

        assertEquals(0, cleanup())
        accounts.forEach { (change, account) -> assertEquals(1, auth.users(account.userId), change) }

        // Only the confirmed age protects an account for good.
        clock.advance(MICROSECOND)
        assertEquals(2, cleanup())
        assertEquals(1, auth.users(accounts.getValue("age confirmed").userId))
    }

    @Test
    fun `an account with a record in any learning table stays`() {
        val other = FullAccount(jdbcClient, auth.createUser()).fill()
        // One row in this table and in no other. The activity refers to a correction of someone else.
        val records =
            mapOf(
                "corrections" to "(user_id, input_type, original_text, corrected_text) VALUES (:userId, 'text', 'a', 'b')",
                "quiz_attempts" to
                    """
                    (user_id, quiz_question_id, selected_choice_id, is_correct)
                    SELECT :userId, quiz_question_id, selected_choice_id, is_correct
                    FROM quiz_attempts WHERE user_id = ${other.userId} LIMIT 1
                    """,
                "user_tag_stats" to "(user_id, tag) VALUES (:userId, 'spacing')",
                "learning_activities" to
                    """
                    (user_id, correction_id, occurred_at)
                    SELECT :userId, id, now() FROM moved
                    """,
                "usage_counters" to "(user_id, usage_date, feature) VALUES (:userId, '2032-01-01', 'ocr')",
                "usage_reservations" to "(user_id, usage_date, feature, units) VALUES (:userId, '2032-01-01', 'ocr', 1)",
            )
        assertEquals(LEARNING_RECORD_TABLES.toSet(), records.keys)
        val accounts =
            records.map { (table, values) ->
                table to
                    signUp().userId.also { userId ->
                        val source =
                            if (table == "learning_activities") {
                                """
                                WITH moved AS (
                                    INSERT INTO corrections (user_id, input_type, original_text, corrected_text)
                                    VALUES (${other.userId}, 'text', 'a', 'b') RETURNING id
                                )
                                """
                            } else {
                                ""
                            }
                        jdbcClient.sql("$source INSERT INTO $table $values").param("userId", userId).update()
                    }
            }
        clock.advance(Duration.ofDays(30))

        assertEquals(0, cleanup())
        accounts.forEach { (table, userId) -> assertEquals(1, auth.users(userId), table) }
    }

    @Test
    fun `every table with user data is known to be a learning record or a part of the account`() {
        val partsOfAccount = setOf("users", "user_identities", "user_roles", "auth_sessions", "auth_refresh_tokens", "auth_events")
        // Has no user column. Its rows exist only below a correction, which is checked.
        val partsOfLearningRecords = setOf("correction_mistakes")

        assertEquals(
            UserOwnedTables.read(jdbcClient, emptyMap()).tables,
            partsOfAccount + LEARNING_RECORD_TABLES + partsOfLearningRecords,
        )
    }

    @Test
    fun `accounts from before the token sign-in never qualify`() {
        val neverReturned = resolve(newSubject())
        // Created right before the update, signed out by it, and gone again during the onboarding.
        val createdJustBefore = signUp(timeBetween = Duration.ofSeconds(10)).userId
        clock.advance(Duration.ofDays(30))

        assertEquals(0, cleanup())
        assertEquals(listOf(1, 1), listOf(neverReturned, createdJustBefore).map(auth::users))

        // The first sign-in itself may take almost as long.
        signUp(timeBetween = Duration.ofSeconds(10) - MICROSECOND)
        clock.advance(Duration.ofHours(24))
        assertEquals(1, cleanup())
    }

    @Test
    fun `an account created while an older version was running never qualifies after the update is repeated`() {
        val beforeRollback = signUp()
        clock.advance(Duration.ofHours(1))
        // The older version creates accounts without an event and offers no onboarding.
        val neverReturned = resolve(newSubject())
        val returned = newSubject().also(::resolve)
        clock.advance(Duration.ofHours(1))
        // Repeating the update starts with this step.
        jdbcClient.sql("DELETE FROM auth_sessions").update()
        val returnedId = resolve(returned).also(auth::signIn)
        clock.advance(Duration.ofDays(30))

        assertEquals(1, cleanup())
        assertEquals(0, auth.users(beforeRollback.userId))
        assertEquals(listOf(1, 1), listOf(neverReturned, returnedId).map(auth::users))
    }

    @Test
    fun `an account whose creation can no longer be judged stays`() {
        val eventsGone = signUp()
        jdbcClient.sql("DELETE FROM auth_events WHERE user_id = :userId").param("userId", eventsGone.userId).update()
        val otherEventOnly = signUp()
        jdbcClient
            .sql("UPDATE auth_events SET event_type = 'signed_out' WHERE user_id = :userId")
            .param("userId", otherEventOnly.userId)
            .update()
        val neverSeen = signUp()
        jdbcClient.sql("UPDATE users SET last_seen_at = NULL WHERE id = :userId").param("userId", neverSeen.userId).update()
        clock.advance(Duration.ofDays(30))

        assertEquals(0, cleanup())
    }

    /** What can overlap with the cleanup. All of them keep the account when they come first. */
    enum class Activity { ONBOARDING, REFRESH, SIGN_IN }

    @ParameterizedTest
    @EnumSource(Activity::class)
    fun `activity that is committed while the cleanup waits keeps the account`(activity: Activity) {
        val account = signUp()
        clock.advance(Duration.ofHours(24))
        val running = async { run(activity, account, pauseBeforeCommit = true) }
        pause.awaitReached()
        // The activity is not committed, so the cleanup still selects the account.
        val cleaned = async { cleanup() }
        locks.awaitBlocked(1)
        pause.release()

        assertEquals(true, running.result())
        assertEquals(0, cleaned.result())
        assertEquals(1, auth.users(account.userId))
    }

    @ParameterizedTest
    @EnumSource(Activity::class)
    fun `activity that waited for the cleanup does not bring the account back`(activity: Activity) {
        val account = signUp()
        clock.advance(Duration.ofHours(24))
        val cleaned = async { cleanup(pause.after(auth.store, AuthSessionStore::lockUser)) }
        pause.awaitReached()
        val waiting = async { run(activity, account, pauseBeforeCommit = false) }
        locks.awaitBlocked(1)
        pause.release()

        assertEquals(1, cleaned.result())
        assertEquals(false, waiting.result())
        assertEquals(0, auth.users(account.userId))
    }

    @Test
    fun `an account that cannot be deleted does not keep the others from being deleted`() {
        val accounts = List(3) { signUp().userId }
        clock.advance(Duration.ofHours(24))
        val failures = mutableListOf<RuntimeException>()
        val failing =
            object : AuthSessionStore by auth.store {
                override fun deleteUser(userId: Long) {
                    check(userId != accounts[1]) { "simulated" }
                    auth.store.deleteUser(userId)
                }
            }

        assertEquals(2, UnfinishedAccountCleanup(failing, auth.deletion(failing), clock).run(failures::add))

        assertEquals("simulated", failures.single().message)
        assertEquals(listOf(0, 1, 0), accounts.map(auth::users))
    }

    @Test
    fun `one run deletes a limited number of accounts and the next one continues`() {
        repeat(UnfinishedAccountCleanup.MAX_ACCOUNTS + 1) { signUp() }
        clock.advance(Duration.ofHours(24))

        assertEquals(UnfinishedAccountCleanup.MAX_ACCOUNTS, cleanup())
        assertEquals(1, cleanup())
    }

    private class Account(
        val userId: Long,
        val subject: String,
        val signedIn: SignInResult.SignedIn,
    )

    /** The two steps of a first sign-in. */
    private fun signUp(timeBetween: Duration = Duration.ZERO): Account {
        val subject = newSubject()
        val userId = resolve(subject)
        clock.advance(timeBetween)
        return Account(userId, subject, auth.signIn(userId))
    }

    private fun newSubject() = "$SUBJECT_PREFIX${UUID.randomUUID()}"

    /** Like the service the login uses, but with the clock of this test. */
    private fun resolve(subject: String): Long =
        transactions.execute {
            OidcIdentityService(identityStore, clock)
                .resolveOrCreate(OidcIdentityProfile(GOOGLE_ISSUER, subject, null, false, "Learner", null))
                .id
        }

    private fun refresh(
        account: Account,
        store: AuthSessionStore = auth.store,
    ) = auth.service(store).refresh(account.signedIn.refreshToken, AuthSessionFixture.CHROME)

    /** Returns whether the activity found the account. */
    private fun run(
        activity: Activity,
        account: Account,
        pauseBeforeCommit: Boolean,
    ): Boolean =
        when (activity) {
            Activity.ONBOARDING -> {
                val store =
                    object : AccountProfileStore by profileStore {
                        override fun confirmAge(
                            userId: Long,
                            now: Instant,
                        ) {
                            profileStore.confirmAge(userId, now)
                            if (pauseBeforeCommit) {
                                pause.here()
                            }
                        }
                    }
                AccountProfileService(store, activityDates, clock, transactionManager)
                    .completeOnboarding(account.userId, UserLevel.BEGINNER, "Europe/Paris") != null
            }
            Activity.REFRESH -> {
                val store = if (pauseBeforeCommit) pause.after(auth.store, AuthSessionStore::recordUserSeen) else auth.store
                refresh(account, store) is RefreshResult.Rotated
            }
            Activity.SIGN_IN ->
                runCatching {
                    transactions.execute {
                        resolve(account.subject)
                        if (pauseBeforeCommit) {
                            // Hibernate writes the changed row when the transaction commits.
                            jdbcClient
                                .sql("UPDATE users SET last_seen_at = :now WHERE id = :userId")
                                .param("now", clock.instant().atOffset(ZoneOffset.UTC))
                                .param("userId", account.userId)
                                .update()
                            pause.here()
                        }
                    }
                }.isSuccess
        }

    private fun cleanup(store: AuthSessionStore = auth.store): Int =
        UnfinishedAccountCleanup(store, auth.deletion(store), clock).run { throw it }

    private fun <T> async(block: () -> T): Future<T> = executor.submit<T> { block() }

    private fun <T> Future<T>.result(): T = get(TIMEOUT.seconds, TimeUnit.SECONDS)

    private companion object {
        const val SUBJECT_PREFIX = "unfinished-"
        val MICROSECOND: Duration = Duration.ofNanos(1_000)
    }
}
