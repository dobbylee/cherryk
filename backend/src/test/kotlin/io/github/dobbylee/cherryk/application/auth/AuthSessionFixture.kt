package io.github.dobbylee.cherryk.application.auth

import com.zaxxer.hikari.HikariDataSource
import io.github.dobbylee.cherryk.infrastructure.persistence.auth.JdbcAdminRoleStore
import io.github.dobbylee.cherryk.infrastructure.persistence.auth.JdbcAuthSessionStore
import io.github.dobbylee.cherryk.support.MutableClock
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import java.sql.DriverManager
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.reflect.KFunction
import kotlin.test.assertTrue

/** Stands in for the real key-based deriver. The first key signs. */
class FakeRefreshTokenDeriver(
    vararg keys: String,
) : RefreshTokenDeriver {
    @Volatile
    var keys: List<String> = keys.toList()

    override fun nextTokens(previousToken: ByteArray): List<ByteArray> =
        keys.map { key ->
            Mac
                .getInstance("HmacSHA256")
                .apply { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")) }
                .doFinal(previousToken)
        }
}

/** Builds the authentication classes on the real database with a controlled clock and keys and reads it back. */
class AuthSessionFixture(
    private val jdbcClient: JdbcClient,
    private val transactionManager: PlatformTransactionManager,
) {
    val clock = MutableClock(START)
    val deriver = FakeRefreshTokenDeriver("test-key")
    val store: AuthSessionStore = JdbcAuthSessionStore(jdbcClient)
    val roles: AdminRoleStore = JdbcAdminRoleStore(jdbcClient)
    val service = service()

    fun service(
        store: AuthSessionStore = this.store,
        deriver: RefreshTokenDeriver = this.deriver,
    ) = AuthSessionService(store, deriver, AdminBootstrap(ADMIN_EMAILS, roles), clock, transactionManager)

    fun deletion(store: AuthSessionStore = this.store) = AccountDeletionService(store, transactionManager)

    fun cleanup(
        store: AuthSessionStore = this.store,
        clock: Clock = this.clock,
    ) = AuthRecordCleanup(store, clock, transactionManager)

    fun createUser(): Long =
        jdbcClient
            .sql("INSERT INTO users (display_name) VALUES ('Auth learner') RETURNING id")
            .query(Long::class.java)
            .single()

    fun signIn(
        userId: Long,
        presentedToken: RefreshToken? = null,
    ): SignInResult.SignedIn =
        service.signIn(userId, LEARNER, CHROME, presentedToken) as SignInResult.SignedIn

    fun createIdentity(userId: Long): String {
        val subject = "subject-$userId"
        jdbcClient
            .sql("INSERT INTO user_identities (issuer, subject, user_id) VALUES (:issuer, :subject, :userId)")
            .param("issuer", GOOGLE_ISSUER)
            .param("subject", subject)
            .param("userId", userId)
            .update()
        return subject
    }

    fun createIdentityWithSpringSession(userId: Long): String {
        val subject = createIdentity(userId)
        val primaryId = UUID.randomUUID().toString()
        jdbcClient
            .sql(
                """
                INSERT INTO spring_session (
                    primary_id, session_id, creation_time, last_access_time,
                    max_inactive_interval, expiry_time, principal_name
                ) VALUES (:id, :id, 0, 0, 1, 9000000000000, :subject)
                """.trimIndent(),
            ).param("id", primaryId)
            .param("subject", subject)
            .update()
        jdbcClient
            .sql("INSERT INTO spring_session_attributes VALUES (:id, 'attribute', decode('00', 'hex'))")
            .param("id", primaryId)
            .update()
        return subject
    }

    fun springSessions(subject: String): Int =
        count("SELECT count(*) FROM spring_session WHERE principal_name = :value", subject)

    fun users(userId: Long): Int = count("SELECT count(*) FROM users WHERE id = :value", userId)

    fun sessions(userId: Long): Int = count("SELECT count(*) FROM auth_sessions WHERE user_id = :value", userId)

    fun tokens(sessionId: Long): Int =
        count("SELECT count(*) FROM auth_refresh_tokens WHERE session_id = :value", sessionId)

    fun events(userId: Long): List<String> =
        jdbcClient
            .sql("SELECT event_type FROM auth_events WHERE user_id = :userId ORDER BY id")
            .param("userId", userId)
            .query { resultSet, _ -> resultSet.getString(1) }
            .list()

    fun count(
        sql: String,
        value: Any,
    ): Int = jdbcClient.sql(sql).param("value", value).query(Int::class.java).single()

    fun clearAuthTables() {
        jdbcClient.sql("DELETE FROM auth_sessions").update()
        jdbcClient.sql("DELETE FROM auth_events").update()
    }

    companion object {
        val START: Instant = Instant.parse("2032-05-01T00:00:00Z")
        val CHROME = DeviceName.fromUserAgent("(Macintosh) Chrome/1")
        val FIREFOX = DeviceName.fromUserAgent("(Windows NT) Firefox/1")
        const val ADMIN_EMAILS = " Admin@cherryk.invalid ,other-admin@cherryk.invalid,"
        val LEARNER = SignInIdentity.Google(GOOGLE_ISSUER, "subject", "learner@cherryk.invalid", true)
    }
}

/** Runs [hook] after every store call, still inside the caller's transaction. */
fun AuthSessionStore.afterEach(hook: (functionName: String) -> Unit): AuthSessionStore {
    val delegate = this
    return Proxy.newProxyInstance(
        AuthSessionStore::class.java.classLoader,
        arrayOf(AuthSessionStore::class.java),
    ) { _, method, arguments ->
        val result =
            try {
                method.invoke(delegate, *(arguments ?: emptyArray()))
            } catch (exception: InvocationTargetException) {
                throw exception.targetException
            }
        hook(method.name)
        result
    } as AuthSessionStore
}

/** Holds a transaction open after one store call until the test lets it continue. */
class PausePoint {
    private val reached = CountDownLatch(1)
    private val released = CountDownLatch(1)

    fun after(
        store: AuthSessionStore,
        function: KFunction<*>,
    ): AuthSessionStore =
        store.afterEach { name ->
            if (name == function.name && reached.count > 0) {
                here()
            }
        }

    fun here() {
        reached.countDown()
        check(released.await(TIMEOUT.seconds, TimeUnit.SECONDS)) { "The pause was never released." }
    }

    fun awaitReached() {
        assertTrue(reached.await(TIMEOUT.seconds, TimeUnit.SECONDS), "The transaction did not reach the pause.")
    }

    fun release() = released.countDown()
}

/** Watches lock waits over its own connection, so it never competes for the pool. */
class LockObserver(
    private val dataSource: HikariDataSource,
) {
    fun awaitBlocked(expected: Int) {
        val deadline = System.nanoTime() + TIMEOUT.toNanos()
        DriverManager
            .getConnection(dataSource.jdbcUrl, dataSource.username, dataSource.password)
            .use { connection ->
                connection
                    .prepareStatement(
                        """
                        SELECT count(*)
                        FROM pg_stat_activity
                        WHERE datname = current_database() AND cardinality(pg_blocking_pids(pid)) > 0
                        """.trimIndent(),
                    ).use { statement ->
                        while (true) {
                            val blocked =
                                statement.executeQuery().use { resultSet ->
                                    resultSet.next()
                                    resultSet.getInt(1)
                                }
                            if (blocked >= expected) {
                                return
                            }
                            check(System.nanoTime() < deadline) { "Expected $expected blocked, found $blocked." }
                        }
                    }
            }
    }
}

val TIMEOUT: Duration = Duration.ofSeconds(20)
