package io.github.dobbylee.cherryk.support

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.AccessTokenIssuer
import io.github.dobbylee.cherryk.application.auth.AdminRoleStore
import io.github.dobbylee.cherryk.application.auth.AuthSessionService
import io.github.dobbylee.cherryk.application.auth.DeviceName
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.SessionOwner
import io.github.dobbylee.cherryk.application.auth.SignInIdentity
import io.github.dobbylee.cherryk.application.auth.SignInResult
import io.github.dobbylee.cherryk.infrastructure.errortracking.SentryErrorTracking
import io.micrometer.core.instrument.MeterRegistry
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.core.Ordered
import org.springframework.dao.DataAccessResourceFailureException
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DelegatingDataSource
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.TransactionSystemException
import org.springframework.web.filter.OncePerRequestFilter
import java.net.HttpCookie
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.Connection
import java.sql.SQLTransientConnectionException
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.test.assertEquals

/**
 * Runs the application's own security filter chain on a real server, with a fake Google,
 * a clock the test controls, and failures it can switch on.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["cherryk.security.admin-emails=$LISTED_ADMIN_EMAIL"],
)
@Import(TokenAuthTestConfiguration::class)
abstract class TokenAuthIntegrationTest : PostgreSqlIntegrationTest() {
    @Autowired
    protected lateinit var jdbcClient: JdbcClient

    @Autowired
    protected lateinit var sessions: AuthSessionService

    @Autowired
    protected lateinit var accessTokens: AccessTokenIssuer

    @Autowired
    protected lateinit var google: FakeOidcProvider

    @Autowired
    protected lateinit var clock: MutableClock

    @Autowired
    protected lateinit var faults: AuthFaults

    @Autowired
    protected lateinit var meters: MeterRegistry

    @Autowired
    private lateinit var activeRequests: ActiveRequests

    @Autowired
    private lateinit var errorTracking: SentryErrorTracking

    @LocalServerPort
    protected var port = 0

    private val http = HttpClient.newHttpClient()
    private lateinit var servletSessionsBefore: Set<String>

    @BeforeEach
    fun prepare() {
        faults.clear()
        google.reset()
        servletSessionsBefore = servletSessions()
        // The budget sends a repeated failure once per hour, so each test starts with a new one.
        errorTracking.stop()
        errorTracking.start()
        sentry.drain()
    }

    @AfterEach
    fun `no request creates a servlet session`() {
        faults.clear()
        assertEquals(emptySet(), servletSessions() - servletSessionsBefore)
    }

    protected fun createUser(ageConfirmed: Boolean = true): Long {
        val userId =
            jdbcClient
                .sql(
                    """
                    INSERT INTO users (display_name, time_zone, age_confirmed_at)
                    VALUES ('Token learner', 'Europe/Paris', CASE WHEN :ageConfirmed THEN now() END)
                    RETURNING id
                    """.trimIndent(),
                ).param("ageConfirmed", ageConfirmed)
                .query(Long::class.java)
                .single()
        jdbcClient
            .sql("INSERT INTO user_identities (issuer, subject, user_id) VALUES (:issuer, :subject, :userId)")
            .param("issuer", GOOGLE_ISSUER)
            .param("subject", "token-$userId")
            .param("userId", userId)
            .update()
        return userId
    }

    protected fun signIn(userId: Long = createUser()): SignedInDevice {
        val identity = SignInIdentity.Google(GOOGLE_ISSUER, "token-$userId", null, false)
        val result = sessions.signIn(userId, identity, DeviceName.UNKNOWN, null) as SignInResult.SignedIn
        return SignedInDevice(
            session = result.session,
            accessToken = accessTokens.issue(userId, result.session.sessionId).value,
            refreshToken = result.refreshToken.encode(),
        )
    }

    protected fun send(
        method: String,
        path: String,
        cookies: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
        body: HttpRequest.BodyPublisher = HttpRequest.BodyPublishers.noBody(),
    ): Reply {
        val request = HttpRequest.newBuilder(URI("http://localhost:$port$path")).method(method, body)
        headers.forEach(request::header)
        if (cookies.isNotEmpty()) {
            request.header("Cookie", cookies.entries.joinToString("; ") { (name, value) -> "$name=$value" })
        }
        val response = http.send(request.build(), HttpResponse.BodyHandlers.ofString())
        return Reply(response.statusCode(), response.body(), response.headers().allValues("Set-Cookie"))
    }

    /** Sends a request the way the web client does, with the CSRF cookie repeated in a header. */
    protected fun post(
        path: String,
        cookies: Map<String, String> = emptyMap(),
        headers: Map<String, String> = emptyMap(),
    ) = send("POST", path, cookies + CSRF_COOKIE, headers + CSRF_HEADER)

    protected fun authSessions(userId: Long): Int = count("SELECT count(*) FROM auth_sessions WHERE user_id = :id", userId)

    protected fun count(
        sql: String,
        id: Long,
    ): Int = jdbcClient.sql(sql).param("id", id).query(Int::class.java).single()

    protected fun events(userId: Long): List<String> =
        jdbcClient
            .sql("SELECT event_type FROM auth_events WHERE user_id = :userId ORDER BY id")
            .param("userId", userId)
            .query { resultSet, _ -> resultSet.getString(1) }
            .list()

    protected fun counter(
        name: String,
        outcome: String,
    ): Double = meters.get(name).tag("outcome", outcome).counter().count()

    /** A response arrives before the server has left the filter that reports its failure. */
    protected fun reportedErrors(): List<SentryEnvelopeText> {
        activeRequests.awaitNone()
        return sentry.drain()
    }

    protected fun servletSessions(): Set<String> =
        jdbcClient
            .sql("SELECT primary_id FROM spring_session")
            .query { resultSet, _ -> resultSet.getString(1) }
            .list()
            .toSet()

    companion object {
        private val sentry = SentryCollector()
        private val csrfToken = UUID.randomUUID().toString()
        val CSRF_COOKIE = mapOf("XSRF-TOKEN" to csrfToken)
        val CSRF_HEADER = mapOf("X-XSRF-TOKEN" to csrfToken)

        @DynamicPropertySource
        @JvmStatic
        fun errorTrackingProperties(registry: DynamicPropertyRegistry) {
            registry.add("cherryk.error-tracking.dsn", sentry::dsn)
        }
    }
}

class SignedInDevice(
    val session: SessionOwner,
    val accessToken: String,
    val refreshToken: String,
) {
    val accessCookie = mapOf("CHERRYK_ACCESS" to accessToken)
    val refreshCookie = mapOf("CHERRYK_REFRESH" to refreshToken)
    val bearer = mapOf("Authorization" to "Bearer $accessToken")
}

class Reply(
    val status: Int,
    val body: String,
    val setCookies: List<String>,
) {
    /** The new value of a cookie, an empty string when it was cleared, or null when it was left alone. */
    fun cookie(name: String): String? =
        setCookies.flatMap(HttpCookie::parse).singleOrNull { it.name == name }?.let { if (it.maxAge == 0L) "" else it.value }
}

/** Switches on failures between the application and its database. */
class AuthFaults {
    @Volatile
    var databaseDown = false

    /** The database goes down after this many more connections, for example after the sign-in check. */
    @Volatile
    var connectionsLeft: Int? = null

    @Volatile
    var roleLookupDown = false

    @Volatile
    var onBegin: RuntimeException? = null

    /** The connection breaks while the commit is answered, after or before it took effect. */
    @Volatile
    var lostCommit: LostCommit? = null

    fun clear() {
        databaseDown = false
        connectionsLeft = null
        roleLookupDown = false
        onBegin = null
        lostCommit = null
    }
}

enum class LostCommit { STORED, NOT_STORED }

/** Counts requests that the server has not finished yet. */
class ActiveRequests : OncePerRequestFilter() {
    private val count = AtomicInteger()

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        count.incrementAndGet()
        try {
            filterChain.doFilter(request, response)
        } finally {
            count.decrementAndGet()
        }
    }

    fun awaitNone() {
        val deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos()
        while (count.get() > 0) {
            check(System.nanoTime() < deadline) { "A request did not finish." }
            Thread.onSpinWait()
        }
    }
}

@TestConfiguration
class TokenAuthTestConfiguration {
    @Bean
    fun activeRequests() = ActiveRequests()

    @Bean
    fun activeRequestsRegistration(filter: ActiveRequests) =
        FilterRegistrationBean(filter).apply { order = Ordered.HIGHEST_PRECEDENCE }

    @Bean
    fun fakeGoogle() = FakeOidcProvider(GOOGLE_ISSUER)

    @Bean
    fun clientRegistrationRepository(google: FakeOidcProvider) =
        InMemoryClientRegistrationRepository(google.registration("google"))

    // Linux reports nanoseconds and PostgreSQL keeps microseconds. This clock stands still, so
    // rounding alone could otherwise put a sign-in before the account it created.
    @Bean
    @Primary
    fun mutableClock() = MutableClock(Instant.now().truncatedTo(ChronoUnit.MICROS))

    @Bean
    @Primary
    fun faultyAdminRoleStore(
        @Qualifier("adminRoleStore") roles: AdminRoleStore,
        faults: AuthFaults,
    ): AdminRoleStore =
        object : AdminRoleStore by roles {
            override fun hasActiveRole(userId: Long): Boolean {
                if (faults.roleLookupDown) {
                    throw DataAccessResourceFailureException(SECRET_IN_MESSAGES)
                }
                return roles.hasActiveRole(userId)
            }
        }

    companion object {
        const val SECRET_IN_MESSAGES = "must-not-leak"

        @Bean
        @JvmStatic
        fun authFaults() = AuthFaults()

        @Bean
        @JvmStatic
        fun faultInjection(faults: AuthFaults) =
            object : BeanPostProcessor {
                override fun postProcessAfterInitialization(
                    bean: Any,
                    beanName: String,
                ): Any =
                    when (bean) {
                        is DataSource -> FaultyDataSource(bean, faults)
                        is PlatformTransactionManager -> FaultyTransactionManager(bean, faults)
                        else -> bean
                    }
            }
    }
}

private class FaultyDataSource(
    target: DataSource,
    private val faults: AuthFaults,
) : DelegatingDataSource(target) {
    override fun getConnection(): Connection {
        val connectionsLeft = faults.connectionsLeft
        faults.connectionsLeft = connectionsLeft?.dec()
        if (faults.databaseDown || connectionsLeft == 0) {
            faults.databaseDown = true
            throw SQLTransientConnectionException(TokenAuthTestConfiguration.SECRET_IN_MESSAGES)
        }
        return super.getConnection()
    }
}

private class FaultyTransactionManager(
    private val delegate: PlatformTransactionManager,
    private val faults: AuthFaults,
) : PlatformTransactionManager {
    override fun getTransaction(definition: TransactionDefinition?): TransactionStatus {
        faults.onBegin?.let { throw it }
        return delegate.getTransaction(definition)
    }

    override fun commit(status: TransactionStatus) {
        when (faults.lostCommit) {
            null -> return delegate.commit(status)
            LostCommit.STORED -> delegate.commit(status)
            LostCommit.NOT_STORED -> delegate.rollback(status)
        }
        throw TransactionSystemException(TokenAuthTestConfiguration.SECRET_IN_MESSAGES)
    }

    override fun rollback(status: TransactionStatus) = delegate.rollback(status)
}

const val LISTED_ADMIN_EMAIL = "listed-admin@cherryk.invalid"
