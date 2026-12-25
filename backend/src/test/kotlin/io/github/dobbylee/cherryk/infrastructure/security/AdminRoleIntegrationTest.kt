package io.github.dobbylee.cherryk.infrastructure.security

import com.zaxxer.hikari.HikariDataSource
import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.AdminBootstrap
import io.github.dobbylee.cherryk.application.auth.AdminRoleStore
import io.github.dobbylee.cherryk.application.auth.AuthSessionFixture
import io.github.dobbylee.cherryk.application.auth.AuthSessionService
import io.github.dobbylee.cherryk.application.auth.AuthSessionStore
import io.github.dobbylee.cherryk.application.auth.AuthenticatedUser
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.LockObserver
import io.github.dobbylee.cherryk.application.auth.LoginMethod
import io.github.dobbylee.cherryk.application.auth.PausePoint
import io.github.dobbylee.cherryk.application.auth.SessionPrincipal
import io.github.dobbylee.cherryk.application.auth.SignInIdentity
import io.github.dobbylee.cherryk.application.auth.SignInResult
import io.github.dobbylee.cherryk.application.auth.TIMEOUT
import io.github.dobbylee.cherryk.application.auth.afterEach
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.github.dobbylee.cherryk.infrastructure.persistence.auth.JdbcAdminRoleStore
import jakarta.servlet.FilterChain
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.authentication.AnonymousAuthenticationToken
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.core.Authentication
import org.springframework.security.core.authority.AuthorityUtils
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.access.ExceptionTranslationFilter
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.access.intercept.RequestAuthorizationContext
import org.springframework.transaction.PlatformTransactionManager
import java.util.Properties
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Supplier
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** Exercises the unwired admin role classes from sign-in to the request decision. */
@SpringBootTest
class AdminRoleIntegrationTest(
    @Autowired private val jdbcClient: JdbcClient,
    @Autowired private val dataSource: HikariDataSource,
    @Autowired private val context: ApplicationContext,
    @Autowired transactionManager: PlatformTransactionManager,
) : PostgreSqlIntegrationTest() {
    private val auth = AuthSessionFixture(jdbcClient, transactionManager)
    private val manager = manager(auth.roles)

    @Test
    fun `a listed verified Google identity becomes an admin once`() {
        val userId = createLearner()
        assertFalse(isAdmin(userId))

        signIn(userId, google(userId, email = " ADMIN@Cherryk.invalid "))
        signIn(userId)

        assertTrue(isAdmin(userId))
        assertEquals(listOf("admin_granted", "signed_in", "signed_in"), auth.events(userId))
        val role = jdbcClient.sql("SELECT * FROM user_roles WHERE user_id = :id").param("id", userId).query().singleRow()
        assertEquals("bootstrap", role["granted_by"])
        assertNull(role["revoked_at"])
    }

    @Test
    fun `every other identity signs in without a role`() {
        val otherSubject = "subject-${createLearner()}"
        mapOf<String, (Long) -> SignInIdentity>(
            "unverified email" to { google(it, emailVerified = false) },
            "other issuer" to { google(it, issuer = "https://issuer.invalid") },
            "unlisted email" to { google(it, email = "learner@cherryk.invalid") },
            "missing email" to { google(it, email = null) },
            "blank email" to { google(it, email = " ") },
            "another user's subject" to { google(it, subject = otherSubject) },
            "local sign-in" to { SignInIdentity.Local },
        ).forEach { (case, identity) ->
            val userId = createLearner()
            // An issuer other than Google must fail even if such an identity is stored.
            jdbcClient
                .sql("INSERT INTO user_identities (issuer, subject, user_id) VALUES ('https://issuer.invalid', :s, :id)")
                .param("s", "subject-$userId")
                .param("id", userId)
                .update()

            signIn(userId, identity(userId))

            assertEquals(0, roleRows(userId), case)
            assertFalse(isAdmin(userId), case)
            assertEquals(listOf("signed_in"), auth.events(userId), case)
        }
    }

    @Test
    fun `an empty admin list grants nothing`() {
        val userId = createLearner()
        val bootstrap = AdminBootstrap(" , ", auth.roles)

        assertFalse(bootstrap.grantIfListed(userId, google(userId, email = ""), auth.clock.instant()))
        assertEquals(0, roleRows(userId))
    }

    @Test
    fun `a revocation applies to the next request and survives another sign-in`() {
        val userId = createLearner()
        signIn(userId)
        assertTrue(isAdmin(userId))

        assertEquals(1, runOperatorSql(REVOKE_ADMIN, userId))
        assertFalse(isAdmin(userId))
        signIn(userId)

        assertFalse(isAdmin(userId))
        assertEquals(0, runOperatorSql(REVOKE_ADMIN, userId))
        assertEquals(listOf("admin_granted", "signed_in", "admin_revoked", "signed_in"), auth.events(userId))
    }

    @Test
    fun `an operator can grant the role and restore a revoked one`() {
        val userId = createLearner()

        assertEquals(1, runOperatorSql(GRANT_ADMIN, userId))
        assertEquals(0, runOperatorSql(GRANT_ADMIN, userId))
        assertTrue(isAdmin(userId))
        assertEquals(1, runOperatorSql(REVOKE_ADMIN, userId))
        assertEquals(1, runOperatorSql(GRANT_ADMIN, userId))

        assertTrue(isAdmin(userId))
        assertEquals(listOf("admin_granted", "admin_revoked", "admin_granted"), auth.events(userId))
    }

    @Test
    fun `concurrent first sign-ins grant the role once`() {
        val userId = createLearner()
        val pause = PausePoint()
        val executor = Executors.newFixedThreadPool(2)
        try {
            // The first recorded event is the grant, so its transaction is still open here.
            val first =
                executor.submit<SignInResult> {
                    signIn(userId, store = pause.after(auth.store, AuthSessionStore::recordEvent))
                }
            pause.awaitReached()
            val second = executor.submit<SignInResult> { signIn(userId) }
            LockObserver(dataSource).awaitBlocked(1)
            pause.release()

            assertIs<SignInResult.SignedIn>(first.get(TIMEOUT.seconds, TimeUnit.SECONDS))
            assertIs<SignInResult.SignedIn>(second.get(TIMEOUT.seconds, TimeUnit.SECONDS))
        } finally {
            pause.release()
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(TIMEOUT.seconds, TimeUnit.SECONDS))
        }

        assertEquals(1, roleRows(userId))
        assertEquals(2, auth.sessions(userId))
        assertEquals(mapOf("admin_granted" to 1, "signed_in" to 2), auth.events(userId).groupingBy { it }.eachCount())
    }

    @Test
    fun `a sign-in that fails after the grant leaves neither role nor event`() {
        val userId = createLearner()
        val failing =
            auth.store.afterEach { name ->
                check(name != AuthSessionStore::createToken.name) { "Simulated failure." }
            }

        assertFailsWith<IllegalStateException> { signIn(userId, store = failing) }
        assertEquals(0, roleRows(userId))
        assertEquals(emptyList(), auth.events(userId))

        signIn(userId)
        assertTrue(isAdmin(userId))
    }

    @Test
    fun `a local sign-in is an admin only while local login is available`() {
        val userId = createLearner()
        signIn(userId, SignInIdentity.Local)
        assertEquals(0, roleRows(userId))
        // A stored role must not rescue a local session either.
        runOperatorSql(GRANT_ADMIN, userId)
        val local = signedIn(userId, LoginMethod.LOCAL)

        listOf(true to true, true to false, false to true, false to false).forEach { (enabled, secureCookies) ->
            assertEquals(
                enabled && !secureCookies,
                manager(auth.roles, enabled, secureCookies).allows(local),
                "enabled=$enabled secureCookies=$secureCookies",
            )
        }
    }

    @Test
    fun `local login does not open admin access to a Google session`() {
        val userId = createLearner()

        assertFalse(manager(auth.roles, true, false).allows(signedIn(userId, LoginMethod.GOOGLE)))
    }

    @Test
    fun `requests without an authenticated device session are denied`() {
        val userId = createLearner()
        signIn(userId)
        val unauthenticated =
            UsernamePasswordAuthenticationToken.unauthenticated(principal(userId, LoginMethod.GOOGLE), null)
        val anonymous =
            AnonymousAuthenticationToken("key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"))
        val otherPrincipal = UsernamePasswordAuthenticationToken.authenticated("someone", null, emptyList())

        listOf(unauthenticated, anonymous, otherPrincipal).forEach { assertFalse(manager.allows(it)) }
    }

    @Test
    fun `a database failure leaves the filters as an error and never reaches the controller`() {
        val userId = createLearner()
        signIn(userId)
        val authentication = signedIn(userId, LoginMethod.GOOGLE)
        val reachable = MockFilterChain()
        passThroughFilters(manager, authentication, reachable)
        assertNotNull(reachable.request)
        val noConnection = DriverManagerDataSource(dataSource.jdbcUrl, dataSource.username, "wrong-password")
        val noTable =
            DriverManagerDataSource(dataSource.jdbcUrl, dataSource.username, dataSource.password).apply {
                connectionProperties = Properties().apply { put("currentSchema", "missing_schema") }
            }

        listOf(noConnection, noTable).forEach { broken ->
            val failing = manager(JdbcAdminRoleStore(JdbcClient.create(broken)))
            val controller = MockFilterChain()

            val exception =
                assertFailsWith<AdminRoleUnavailableException> {
                    passThroughFilters(failing, authentication, controller)
                }

            assertNull(controller.request)
            assertEquals("The admin role could not be checked.", exception.message)
        }
    }

    @Test
    fun `identities do not print the email or subject`() {
        val text = google(1).toString()

        listOf("admin@", "subject-1").forEach { assertFalse(text.contains(it, ignoreCase = true)) }
    }

    @Test
    fun `the running application still uses the email list and registers none of these classes`() {
        listOf(
            AdminBootstrap::class.java,
            AdminRoleStore::class.java,
            AdminRoleAuthorizationManager::class.java,
            AuthSessionService::class.java,
        ).forEach { assertEquals(emptyList(), context.getBeanNamesForType(it).toList()) }
        assertIs<AdminAuthorizationManager>(context.getBean(AuthorizationManager::class.java))
    }

    private fun createLearner(): Long = auth.createUser().also(auth::createIdentity)

    private fun google(
        userId: Long,
        issuer: String = GOOGLE_ISSUER,
        subject: String = "subject-$userId",
        email: String? = "admin@cherryk.invalid",
        emailVerified: Boolean = true,
    ) = SignInIdentity.Google(issuer, subject, email, emailVerified)

    private fun signIn(
        userId: Long,
        identity: SignInIdentity = google(userId),
        store: AuthSessionStore = auth.store,
    ): SignInResult = auth.service(store).signIn(userId, identity, AuthSessionFixture.CHROME, null)

    private fun roleRows(userId: Long) = auth.count("SELECT count(*) FROM user_roles WHERE user_id = :value", userId)

    /** Returns the number of audit events the statement wrote. */
    private fun runOperatorSql(
        sql: String,
        userId: Long,
    ): Int = jdbcClient.sql(sql).param("userId", userId).update()

    private fun manager(
        roles: AdminRoleStore,
        localLoginEnabled: Boolean = false,
        secureCookies: Boolean = true,
    ) = AdminRoleAuthorizationManager(roles, localLoginEnabled, secureCookies)

    private fun isAdmin(userId: Long): Boolean = manager.allows(signedIn(userId, LoginMethod.GOOGLE))

    private fun AdminRoleAuthorizationManager.allows(authentication: Authentication): Boolean =
        authorize(Supplier { authentication }, RequestAuthorizationContext(MockHttpServletRequest())).isGranted

    /** Runs the decision behind Spring Security's own exception handling. */
    private fun passThroughFilters(
        manager: AdminRoleAuthorizationManager,
        authentication: Authentication,
        endOfChain: FilterChain,
    ) {
        val translation =
            ExceptionTranslationFilter { _, _, _ -> fail("The authentication entry point was called.") }.apply {
                setAccessDeniedHandler { _, _, _ -> fail("The access denied handler was called.") }
            }
        val authorization =
            AuthorizationFilter { user, request -> manager.authorize(user, RequestAuthorizationContext(request)) }
        SecurityContextHolder.getContext().authentication = authentication
        try {
            translation.doFilter(
                MockHttpServletRequest("GET", "/api/v1/admin/access"),
                MockHttpServletResponse(),
                { request, response -> authorization.doFilter(request, response, endOfChain) },
            )
        } finally {
            SecurityContextHolder.clearContext()
        }
    }

    private fun signedIn(
        userId: Long,
        method: LoginMethod,
    ): Authentication = UsernamePasswordAuthenticationToken.authenticated(principal(userId, method), null, emptyList())

    private fun principal(
        userId: Long,
        method: LoginMethod,
    ) = object : SessionPrincipal {
        override val applicationUser = AuthenticatedUser(userId, "Test learner", UserLevel.BEGINNER)
        override val loginMethod = method
    }

    private companion object {
        // The operator's procedure. One statement, so the role and its event cannot diverge.
        val REVOKE_ADMIN =
            """
            WITH revoked AS (
                UPDATE user_roles
                SET revoked_at = now()
                WHERE user_id = :userId AND role = 'admin' AND revoked_at IS NULL
                RETURNING user_id, revoked_at
            )
            INSERT INTO auth_events (user_id, event_type, occurred_at)
            SELECT user_id, 'admin_revoked', revoked_at FROM revoked
            """.trimIndent()

        val GRANT_ADMIN =
            """
            WITH granted AS (
                INSERT INTO user_roles (user_id, role, granted_by, granted_at)
                VALUES (:userId, 'admin', 'operator', now())
                ON CONFLICT (user_id, role) DO UPDATE
                SET granted_by = 'operator', granted_at = now(), revoked_at = NULL
                WHERE user_roles.revoked_at IS NOT NULL
                RETURNING user_id, granted_at
            )
            INSERT INTO auth_events (user_id, event_type, occurred_at)
            SELECT user_id, 'admin_granted', granted_at FROM granted
            """.trimIndent()
    }
}
