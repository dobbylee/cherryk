package io.github.dobbylee.cherryk.infrastructure.security

import com.nimbusds.jwt.SignedJWT
import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import io.github.dobbylee.cherryk.support.FakeOidcProvider
import io.github.dobbylee.cherryk.support.MutableClock
import io.github.dobbylee.cherryk.support.form
import io.github.dobbylee.cherryk.support.sha256
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.context.annotation.Bean
import org.springframework.core.annotation.Order
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.csrf.CookieCsrfTokenRepository
import java.net.CookieManager
import java.net.HttpCookie
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Runs whole logins over HTTP against a provider that checks PKCE and accepts each code once. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class StatelessLoginIntegrationTest(
    @Autowired private val login: LoginFixture,
    @Autowired private val identityResolver: OidcIdentityResolver,
    @Autowired private val authorizedClients: OAuth2AuthorizedClientService,
    @Autowired private val jdbcClient: JdbcClient,
    @LocalServerPort private val port: Int,
) : PostgreSqlIntegrationTest() {
    private val subject = "stateless-${UUID.randomUUID()}"
    private val email = "$subject@example.com"
    private lateinit var sessionsBefore: Set<String>

    @BeforeEach
    fun prepare() {
        login.provider.subject = subject
        login.provider.email = email
        login.provider.tokenRequests.set(0)
        login.provider.issuedSecrets.clear()
        sessionsBefore = sessionIds()
    }

    @AfterEach
    fun `no login creates a session`() {
        jdbcClient.sql("DELETE FROM users WHERE email = :email").param("email", email).update()
        assertEquals(emptySet(), sessionIds() - sessionsBefore)
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `a login completes with PKCE and keeps nothing on the server`(output: CapturedOutput) {
        val browser = Browser()
        val authorization = browser.startLogin()
        val cookie = SignedJWT.parse(assertNotNull(browser.oauthCookie)).jwtClaimsSet
        val sent = form(authorization.rawQuery)
        assertEquals("S256", sent["code_challenge_method"])
        assertEquals(sent["code_challenge"], sha256(cookie.getStringClaim("code_verifier")))
        assertEquals(sent["nonce"], sha256(cookie.getStringClaim("nonce")))

        assertEquals(SUCCEEDED, browser.finishLogin(authorization))

        assertEquals(1, login.provider.tokenRequests.get())
        assertNotNull(identityResolver.findExisting(GOOGLE_ISSUER, subject))
        assertNull(authorizedClients.loadAuthorizedClient<OAuth2AuthorizedClient>("google", subject))
        assertNull(browser.oauthCookie)
        assertFalse("CHERRYK_SESSION" in browser.receivedCookies)

        val loginSecrets = listOf("state", "nonce", "code_verifier").map(cookie::getStringClaim)
        assertEquals(4, login.provider.issuedSecrets.size, "code, access, refresh, and ID token")
        (loginSecrets + login.provider.issuedSecrets + sent.getValue("nonce") + email).forEach {
            assertFalse(output.all.contains(it))
        }
    }

    @Test
    fun `a repeated callback fails with and without a kept copy of the cookie`() {
        val browser = Browser()
        val authorization = browser.startLogin()
        val kept = assertNotNull(browser.oauthCookie)
        val callback = browser.visit(authorization)
        assertEquals(SUCCEEDED, browser.follow(callback))

        assertEquals(FAILED, browser.follow(callback))
        assertEquals(1, login.provider.tokenRequests.get(), "the browser no longer has the cookie")

        browser.oauthCookie = kept
        assertEquals(FAILED, browser.follow(callback))
        assertEquals(2, login.provider.tokenRequests.get(), "the provider refuses the used code")
    }

    @Test
    fun `an unusable cookie fails before the provider is asked`() {
        val accessToken = JwtAccessTokenIssuer(login.keys, login.clock).issue(userId = 1, sessionId = 1).value
        mapOf<String, (String) -> String?>(
            "missing" to { null },
            "tampered" to { it.replaceAfterLast('.', "AAAA") },
            "access token" to { accessToken },
        ).forEach { (case, change) ->
            val browser = Browser()
            val authorization = browser.startLogin()
            browser.oauthCookie = change(assertNotNull(browser.oauthCookie))

            assertEquals(FAILED, browser.finishLogin(authorization), case)
            assertNull(browser.oauthCookie, case)
            assertFalse("CHERRYK_SESSION" in browser.receivedCookies, case)
        }
        assertEquals(0, login.provider.tokenRequests.get())
        assertNull(identityResolver.findExisting(GOOGLE_ISSUER, subject))
    }

    @Test
    fun `a login that takes ten minutes fails`() {
        val browser = Browser()
        val authorization = browser.startLogin()
        // Only the server's clock moves, so the browser still sends the cookie.
        login.clock.advance(Duration.ofMinutes(10))

        assertEquals(FAILED, browser.finishLogin(authorization))
        assertEquals(0, login.provider.tokenRequests.get())
    }

    @Test
    fun `a cancelled login fails and ends`() {
        val browser = Browser()
        val state = form(browser.startLogin().rawQuery).getValue("state")

        assertEquals(FAILED, browser.follow(callback("error=access_denied&state=$state")))
        assertNull(browser.oauthCookie)
        assertEquals(0, login.provider.tokenRequests.get())
    }

    @Test
    fun `with two login tabs only the later one succeeds, in either order`() {
        val browser = Browser()
        val first = browser.startLogin()
        val second = browser.startLogin()

        assertEquals(FAILED, browser.finishLogin(first))
        assertEquals(0, login.provider.tokenRequests.get())
        assertEquals(SUCCEEDED, browser.finishLogin(second))

        val older = browser.startLogin()
        assertEquals(SUCCEEDED, browser.finishLogin(browser.startLogin()))
        assertEquals(FAILED, browser.finishLogin(older))
    }

    @Test
    fun `a code issued for another login is refused by PKCE and by the nonce`() {
        val victim = Browser()
        val victimState = form(victim.startLogin().rawQuery).getValue("state")
        val stolenCode = form(Browser().run { visit(startLogin()) }.rawQuery).getValue("code")

        assertEquals(FAILED, victim.follow(callback("code=$stolenCode&state=$victimState")))
        assertEquals(1, login.provider.tokenRequests.get())

        // The right verifier with another nonce gets past the provider but not past the ID token check.
        val browser = Browser()
        val authorization = browser.startLogin()
        val claims = SignedJWT.parse(assertNotNull(browser.oauthCookie)).jwtClaimsSet
        browser.oauthCookie =
            PurposeJwts(
                login.keys,
                AuthKeyPurpose.OAUTH_STATE,
                "cherryk-oauth+jwt",
                "https://cherryk.kr/oauth",
                "cherryk-oauth",
                login.clock,
            ).encode(Duration.ofMinutes(10)) {
                listOf("reg", "state", "code_verifier", "redirect_uri").forEach { claim(it, claims.getClaim(it)) }
                claim("nonce", "other")
            }
        assertEquals(FAILED, browser.finishLogin(authorization))
        assertEquals(2, login.provider.tokenRequests.get())
        assertNull(identityResolver.findExisting(GOOGLE_ISSUER, subject))
    }

    private fun callback(query: String) = URI("http://localhost:$port/api/auth/callback/google?$query")

    private fun sessionIds(): Set<String> =
        jdbcClient
            .sql("SELECT primary_id FROM spring_session")
            .query(String::class.java)
            .list()
            .filterNotNull()
            .toSet()

    /** Applies cookie paths and expiry like a browser but stops at every redirect. */
    private inner class Browser {
        private val cookies = CookieManager()
        private val http = HttpClient.newBuilder().cookieHandler(cookies).build()
        val receivedCookies = mutableSetOf<String>()

        var oauthCookie: String?
            get() = stored()?.value
            set(value) {
                stored()?.let { cookies.cookieStore.remove(null, it) }
                if (value != null) {
                    val cookie = HttpCookie("CHERRYK_OAUTH", value)
                    cookie.version = 0
                    // CookieManager stores localhost this way, and only an equal cookie is replaced or cleared.
                    cookie.domain = "localhost.local"
                    cookie.path = "/api/auth/callback"
                    cookies.cookieStore.add(callback(""), cookie)
                }
            }

        fun startLogin(): URI = visit(URI("http://localhost:$port/api/auth/login/google"))

        fun finishLogin(authorization: URI): String = follow(visit(authorization))

        fun follow(callback: URI): String = visit(callback).let { "${it.path}?${it.query.orEmpty()}" }

        fun visit(uri: URI): URI {
            val response = http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.discarding())
            receivedCookies += response.headers().allValues("Set-Cookie").map { it.substringBefore('=') }
            assertEquals(302, response.statusCode(), uri.path)
            return uri.resolve(response.headers().firstValue("Location").get())
        }

        private fun stored(): HttpCookie? = cookies.cookieStore.cookies.singleOrNull { it.name == "CHERRYK_OAUTH" }
    }

    class LoginFixture : AutoCloseable {
        val provider = FakeOidcProvider(GOOGLE_ISSUER)
        val keys = AuthKeys.parse("k1:$SECRET_A")
        val clock = MutableClock(Instant.now())

        override fun close() = provider.close()
    }

    /** Takes the login paths over from the application's own chain, which still uses sessions. */
    @TestConfiguration
    class StatelessLoginConfiguration {
        @Bean
        fun loginFixture() = LoginFixture()

        @Bean
        @Order(0)
        fun statelessLoginFilterChain(
            http: HttpSecurity,
            login: LoginFixture,
            oidcUserService: ProvisioningOidcUserService,
        ): SecurityFilterChain {
            val registrations = InMemoryClientRegistrationRepository(login.provider.registration("google"))
            return http
                .securityMatcher("/api/auth/**")
                .authorizeHttpRequests { it.anyRequest().permitAll() }
                .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
                .requestCache { it.disable() }
                .csrf { it.spa().csrfTokenRepository(CookieCsrfTokenRepository.withHttpOnlyFalse()) }
                .oauth2Login { oauth ->
                    oauth
                        .clientRegistrationRepository(registrations)
                        .authorizedClientRepository(DiscardingAuthorizedClientRepository())
                        .defaultSuccessUrl("/", true)
                        .failureHandler(SessionlessLoginFailureHandler())
                        .authorizationEndpoint {
                            it
                                .baseUri("/api/auth/login")
                                .authorizationRequestRepository(
                                    SignedCookieAuthorizationRequestRepository(
                                        registrations,
                                        login.keys,
                                        AuthCookies(secure = false),
                                        login.clock,
                                    ),
                                )
                        }.redirectionEndpoint { it.baseUri("/api/auth/callback/*") }
                        .userInfoEndpoint { it.oidcUserService(oidcUserService) }
                }.build()
        }
    }

    private companion object {
        const val SUCCEEDED = "/?"
        const val FAILED = "/?authError=login_failed"
    }
}
