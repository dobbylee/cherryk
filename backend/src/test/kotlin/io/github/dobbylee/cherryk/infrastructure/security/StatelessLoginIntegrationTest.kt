package io.github.dobbylee.cherryk.infrastructure.security

import com.nimbusds.jwt.SignedJWT
import io.github.dobbylee.cherryk.support.TestBrowser
import io.github.dobbylee.cherryk.support.TokenAuthIntegrationTest
import io.github.dobbylee.cherryk.support.form
import io.github.dobbylee.cherryk.support.sha256
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService
import java.net.URI
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** Runs whole logins over HTTP against a provider that checks PKCE and accepts each code once. */
class StatelessLoginIntegrationTest(
    @Autowired private val authorizedClients: OAuth2AuthorizedClientService,
    @Autowired private val keys: AuthKeys,
) : TokenAuthIntegrationTest() {
    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `a login completes with PKCE and keeps nothing on the server`(output: CapturedOutput) {
        val browser = TestBrowser(port)
        val authorization = browser.startLogin()
        val cookie = SignedJWT.parse(assertNotNull(browser.cookie(OAUTH))).jwtClaimsSet
        val sent = form(authorization.rawQuery)
        assertEquals("S256", sent["code_challenge_method"])
        assertEquals(sent["code_challenge"], sha256(cookie.getStringClaim("code_verifier")))
        assertEquals(sent["nonce"], sha256(cookie.getStringClaim("nonce")))

        assertEquals(SUCCEEDED, browser.finishLogin(authorization))

        assertEquals(1, google.tokenRequests.get())
        assertNotNull(userId())
        assertNull(authorizedClients.loadAuthorizedClient<OAuth2AuthorizedClient>("google", google.subject))
        assertNull(browser.cookie(OAUTH))
        assertFalse("CHERRYK_SESSION" in browser.receivedCookies)

        val loginSecrets =
            listOf("state", "nonce", "code_verifier").map(cookie::getStringClaim) +
                listOf("CHERRYK_ACCESS", "CHERRYK_REFRESH").map { assertNotNull(browser.cookie(it)) }
        assertEquals(4, google.issuedSecrets.size, "code, access, refresh, and ID token")
        (loginSecrets + google.issuedSecrets + sent.getValue("nonce") + google.email).forEach {
            assertFalse(output.all.contains(it))
        }
    }

    @Test
    fun `a repeated callback fails with and without a kept copy of the cookie`() {
        val browser = TestBrowser(port)
        val authorization = browser.startLogin()
        val kept = assertNotNull(browser.cookie(OAUTH))
        val callback = browser.visit(authorization)
        assertEquals(SUCCEEDED, browser.follow(callback))

        assertEquals(FAILED, browser.follow(callback))
        assertEquals(1, google.tokenRequests.get(), "the browser no longer has the cookie")

        browser.setCookie(OAUTH, kept, OAUTH_PATH)
        assertEquals(FAILED, browser.follow(callback))
        assertEquals(2, google.tokenRequests.get(), "the provider refuses the used code")
    }

    @Test
    fun `an unusable cookie fails before the provider is asked`() {
        val accessToken = JwtAccessTokenIssuer(keys, clock).issue(userId = 1, sessionId = 1).value
        mapOf<String, (String) -> String?>(
            "missing" to { null },
            "tampered" to { it.replaceAfterLast('.', "AAAA") },
            "access token" to { accessToken },
        ).forEach { (case, change) ->
            val browser = TestBrowser(port)
            val authorization = browser.startLogin()
            browser.setCookie(OAUTH, change(assertNotNull(browser.cookie(OAUTH))), OAUTH_PATH)

            assertEquals(FAILED, browser.finishLogin(authorization), case)
            assertNull(browser.cookie(OAUTH), case)
            assertFalse("CHERRYK_SESSION" in browser.receivedCookies, case)
        }
        assertEquals(0, google.tokenRequests.get())
        assertNull(userId())
    }

    @Test
    fun `a login that takes ten minutes fails`() {
        val browser = TestBrowser(port)
        val authorization = browser.startLogin()
        // Only the server's clock moves, so the browser still sends the cookie.
        clock.advance(Duration.ofMinutes(10))

        assertEquals(FAILED, browser.finishLogin(authorization))
        assertEquals(0, google.tokenRequests.get())
    }

    @Test
    fun `a cancelled login fails and ends`() {
        val browser = TestBrowser(port)
        val state = form(browser.startLogin().rawQuery).getValue("state")

        assertEquals(FAILED, browser.follow(callback("error=access_denied&state=$state")))
        assertNull(browser.cookie(OAUTH))
        assertEquals(0, google.tokenRequests.get())
    }

    @Test
    fun `with two login tabs only the later one succeeds, in either order`() {
        val browser = TestBrowser(port)
        val first = browser.startLogin()
        val second = browser.startLogin()

        assertEquals(FAILED, browser.finishLogin(first))
        assertEquals(0, google.tokenRequests.get())
        assertEquals(SUCCEEDED, browser.finishLogin(second))

        val older = browser.startLogin()
        assertEquals(SUCCEEDED, browser.finishLogin(browser.startLogin()))
        assertEquals(FAILED, browser.finishLogin(older))
    }

    @Test
    fun `a code issued for another login is refused by PKCE and by the nonce`() {
        val victim = TestBrowser(port)
        val victimState = form(victim.startLogin().rawQuery).getValue("state")
        val stolenCode = form(TestBrowser(port).run { visit(startLogin()) }.rawQuery).getValue("code")

        assertEquals(FAILED, victim.follow(callback("code=$stolenCode&state=$victimState")))
        assertEquals(1, google.tokenRequests.get())

        // The right verifier with another nonce gets past the provider but not past the ID token check.
        val browser = TestBrowser(port)
        val authorization = browser.startLogin()
        val claims = SignedJWT.parse(assertNotNull(browser.cookie(OAUTH))).jwtClaimsSet
        val otherNonce =
            PurposeJwts(
                keys,
                AuthKeyPurpose.OAUTH_STATE,
                "cherryk-oauth+jwt",
                "https://cherryk.kr/oauth",
                "cherryk-oauth",
                clock,
            ).encode(Duration.ofMinutes(10)) {
                listOf("reg", "state", "code_verifier", "redirect_uri").forEach { claim(it, claims.getClaim(it)) }
                claim("nonce", "other")
            }
        browser.setCookie(OAUTH, otherNonce, OAUTH_PATH)
        assertEquals(FAILED, browser.finishLogin(authorization))
        assertEquals(2, google.tokenRequests.get())
        assertNull(userId())
    }

    private fun callback(query: String) = URI("http://localhost:$port/api/auth/callback/google?$query")

    private fun userId(): Long? =
        jdbcClient
            .sql("SELECT user_id FROM user_identities WHERE subject = :subject")
            .param("subject", google.subject)
            .query(Long::class.java)
            .optional()
            .orElse(null)

    private companion object {
        const val OAUTH = "CHERRYK_OAUTH"
        const val OAUTH_PATH = "/api/auth/callback"
        const val SUCCEEDED = "/?"
        const val FAILED = "/?authError=login_failed"
    }
}
