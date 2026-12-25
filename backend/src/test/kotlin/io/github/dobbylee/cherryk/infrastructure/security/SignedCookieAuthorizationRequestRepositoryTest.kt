package io.github.dobbylee.cherryk.infrastructure.security

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import com.nimbusds.jose.JOSEObjectType
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.MACSigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.PlainJWT
import com.nimbusds.jwt.SignedJWT
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import io.github.dobbylee.cherryk.support.MutableClock
import jakarta.servlet.http.Cookie
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.LoggerFactory
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.security.oauth2.client.registration.ClientRegistration
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository
import org.springframework.security.oauth2.core.AuthorizationGrantType
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest
import java.time.Duration
import java.time.Instant
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SignedCookieAuthorizationRequestRepositoryTest {
    private val keys = AuthKeys.parse("k1:$SECRET_A")
    private val clock = MutableClock(ISSUED_AT)

    @Test
    fun `the cookie carries only what the callback needs`() {
        val token = SignedJWT.parse(save())

        assertEquals(
            mapOf<String, Any>("alg" to "HS256", "typ" to "cherryk-oauth+jwt", "kid" to "k1"),
            token.header.toJSONObject(),
        )
        assertEquals(
            mapOf<String, Any>(
                "iss" to "https://cherryk.kr/oauth",
                "aud" to "cherryk-oauth",
                "iat" to ISSUED_AT.epochSecond,
                "exp" to ISSUED_AT.epochSecond + 600,
                "reg" to "google",
                "state" to STATE,
                "nonce" to NONCE,
                "code_verifier" to VERIFIER,
                "redirect_uri" to REDIRECT_URI,
            ),
            token.jwtClaimsSet.toJSONObject(),
        )
    }

    @Test
    fun `the callback gets the request back and the cookie is cleared with the attributes it was set with`() {
        listOf(true to "; Secure", false to "").forEach { (secure, secureAttribute) ->
            val repository = repository(secure = secure)
            val saved = MockHttpServletResponse()
            repository.saveAuthorizationRequest(authorizationRequest(), MockHttpServletRequest(), saved)
            val (value, attributes) = parse(saved)
            assertEquals("Path=/api/auth/callback; Max-Age=600$secureAttribute; HttpOnly; SameSite=Lax", attributes)

            val callback = callback(value)
            val removed = MockHttpServletResponse()
            val restored = assertNotNull(repository.removeAuthorizationRequest(callback, removed))

            assertEquals("https://provider.invalid/authorize", restored.authorizationUri)
            assertEquals("client", restored.clientId)
            assertEquals(setOf("openid", "email"), restored.scopes)
            assertEquals(REDIRECT_URI, restored.redirectUri)
            assertEquals(STATE, restored.state)
            assertEquals(
                mapOf<String, Any>("registration_id" to "google", "nonce" to NONCE, "code_verifier" to VERIFIER),
                restored.attributes,
            )
            assertEquals("" to "Path=/api/auth/callback; Max-Age=0$secureAttribute; HttpOnly; SameSite=Lax", parse(removed))
            assertNull(callback.getSession(false))
        }
    }

    @Test
    fun `the cookie is accepted until its expiry and rejected from that instant`() {
        val value = save()

        clock.advance(Duration.ofMinutes(10).minusNanos(1))
        assertNotNull(load(value))
        clock.advance(Duration.ofNanos(1))
        assertNull(load(value))
        assertUnusable(value)
    }

    @Test
    fun `another tab's state is rejected without ending the login that owns the cookie`() {
        val value = save()

        listOf("other", "", null).forEach { state ->
            val response = MockHttpServletResponse()
            assertNull(repository().removeAuthorizationRequest(callback(value, state = state), response))
            assertNull(response.getHeader("Set-Cookie"), "state=$state")
        }
        assertNotNull(load(value))
    }

    @Test
    fun `a callback that arrives without the cookie leaves the browser's cookie alone`() {
        val response = MockHttpServletResponse()

        assertNull(repository().removeAuthorizationRequest(callback(), response))
        assertNull(response.getHeader("Set-Cookie"))
    }

    @Test
    fun `a correctly signed cookie is rejected when one claim is wrong`() {
        assertNotNull(load(forge()))

        mapOf(
            "exp missing" to forge { expirationTime(null) },
            "issuer missing" to forge { issuer(null) },
            "access token issuer" to forge { issuer("https://cherryk.kr") },
            "audience missing" to forge { audience(null as String?) },
            "access token audience" to forge { audience("cherryk-api") },
            "registration missing" to forge { claim("reg", null) },
            "unknown registration" to forge { claim("reg", "other") },
            "state missing" to forge { claim("state", null) },
            "nonce missing" to forge { claim("nonce", null) },
            "verifier missing" to forge { claim("code_verifier", null) },
            "redirect URI missing" to forge { claim("redirect_uri", null) },
            "no type" to forge(type = null),
            "generic type" to forge(type = "JWT"),
            "access token type" to forge(type = "at+jwt"),
        ).forEach { (case, value) -> assertUnusable(value, case) }
    }

    @Test
    fun `tampered, unsigned, and foreign cookies are rejected`() {
        val (header, payload, signature) = save().split('.')
        val otherPayload = forge { claim("nonce", "other") }.split('.')[1]

        mapOf(
            "changed payload" to "$header.$otherPayload.$signature",
            "no signature" to "$header.$payload.",
            "alg none" to PlainJWT(SignedJWT.parse(save()).jwtClaimsSet).serialize(),
            "access key" to forge(key = key(AuthKeyPurpose.ACCESS_JWT)),
            "refresh key" to forge(key = key(AuthKeyPurpose.REFRESH_ROTATION)),
            "unknown key" to forge(kid = "k2"),
            "HS384" to forge(algorithm = JWSAlgorithm.HS384, key = key() + key()),
            "access token" to JwtAccessTokenIssuer(keys, clock).issue(userId = 42, sessionId = 7).value,
            "not a token" to "garbage",
            "empty" to "",
        ).forEach { (case, value) -> assertUnusable(value, case) }
    }

    @Test
    fun `the login cookie is not an access token`() {
        assertNull(JwtAccessTokenVerifier(keys, clock).verify(save()))
    }

    @Test
    fun `two cookies of the same name are rejected`() {
        val value = save()
        val request = callback(value, value)

        assertNull(repository().loadAuthorizationRequest(request))
    }

    @Test
    fun `a request that does not fit in a cookie or lacks a check is not started`() {
        val baseLength = save().length
        assertTrue(baseLength < 1_000, "$baseLength")

        val incomplete =
            listOf("registration_id", "nonce", "code_verifier").map { name ->
                authorizationRequest { attributes { it.remove(name) } }
            } + authorizationRequest { state(null) } + authorizationRequest { redirectUri(null) }
        val oversized = authorizationRequest { redirectUri("https://cherryk.kr/" + "a".repeat(3_000)) }
        (incomplete + oversized).forEach { request ->
            val response = MockHttpServletResponse()
            val error =
                assertFailsWith<IllegalStateException> {
                    repository().saveAuthorizationRequest(request, MockHttpServletRequest(), response)
                }
            assertNull(response.getHeader("Set-Cookie"))
            listOf(STATE, NONCE, VERIFIER).forEach { assertFalse(error.message.orEmpty().contains(it)) }
        }
        assertUnusable(forge { claim("extra", "a".repeat(3_000)) })
    }

    @Test
    fun `a key change accepts pending logins until the old key is removed`() {
        val value = save()

        assertNotNull(load(value, AuthKeys.parse("k2:$SECRET_B,k1:$SECRET_A")))
        assertNull(load(value, AuthKeys.parse("k2:$SECRET_B")))
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `login secrets stay out of string forms and trace logs`(output: CapturedOutput) {
        val value = save()
        val loggers =
            listOf("org.springframework.security.oauth2", "io.github.dobbylee.cherryk")
                .map { LoggerFactory.getLogger(it) as Logger }
        val previousLevels = loggers.map { it.level }
        loggers.forEach { it.level = Level.TRACE }
        val restored =
            try {
                load(value.dropLast(4) + "AAAA")
                load(value.substringBeforeLast('.'))
                load(forge(kid = "k2"))
                load(value)
            } finally {
                loggers.zip(previousLevels).forEach { (logger, level) -> logger.level = level }
            }

        assertTrue(output.all.contains("Failed to process JWT"), "trace logging was not captured")
        val printed = output.all + repository() + assertNotNull(restored)
        (value.split('.') + listOf(STATE, NONCE, VERIFIER, SECRET_A)).forEach { assertFalse(printed.contains(it)) }
    }

    private fun repository(
        keys: AuthKeys = this.keys,
        secure: Boolean = true,
    ) = SignedCookieAuthorizationRequestRepository(
        InMemoryClientRegistrationRepository(REGISTRATION),
        keys,
        AuthCookies(secure),
        clock,
    )

    private fun save(): String {
        val response = MockHttpServletResponse()
        repository().saveAuthorizationRequest(authorizationRequest(), MockHttpServletRequest(), response)
        return parse(response).first
    }

    private fun load(
        value: String,
        keys: AuthKeys = this.keys,
    ) = repository(keys).loadAuthorizationRequest(callback(value))

    /** Rejected, and cleared because no later callback could use it either. */
    private fun assertUnusable(
        value: String,
        case: String = "",
    ) {
        val response = MockHttpServletResponse()
        assertNull(repository().removeAuthorizationRequest(callback(value), response), case)
        assertEquals("", parse(response).first, case)
    }

    private fun callback(
        vararg values: String,
        state: String? = STATE,
    ) = MockHttpServletRequest("GET", "/api/auth/callback/google").apply {
        setCookies(*values.map { Cookie("CHERRYK_OAUTH", it) }.toTypedArray())
        state?.let { addParameter("state", it) }
    }

    /** The cookie value and its attributes, without the Expires that repeats Max-Age. */
    private fun parse(response: MockHttpServletResponse): Pair<String, String> {
        val (pair, attributes) = assertNotNull(response.getHeaders("Set-Cookie").single()).split("; ", limit = 2)
        assertEquals("CHERRYK_OAUTH", pair.substringBefore('='))
        return pair.substringAfter('=') to attributes.replace(Regex("Expires=[^;]*; "), "")
    }

    private fun authorizationRequest(change: OAuth2AuthorizationRequest.Builder.() -> Unit = {}): OAuth2AuthorizationRequest =
        OAuth2AuthorizationRequest
            .authorizationCode()
            .authorizationUri("https://provider.invalid/authorize")
            .clientId("client")
            .scopes(setOf("openid", "email"))
            .redirectUri(REDIRECT_URI)
            .state(STATE)
            .attributes(mapOf("registration_id" to "google", "nonce" to NONCE, "code_verifier" to VERIFIER))
            .apply(change)
            .build()

    /** A valid cookie unless an argument changes it. */
    private fun forge(
        type: String? = "cherryk-oauth+jwt",
        kid: String = "k1",
        algorithm: JWSAlgorithm = JWSAlgorithm.HS256,
        key: ByteArray = key(),
        change: JWTClaimsSet.Builder.() -> Unit = {},
    ): String {
        val header = JWSHeader.Builder(algorithm).keyID(kid).type(type?.let(::JOSEObjectType)).build()
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer("https://cherryk.kr/oauth")
                .audience("cherryk-oauth")
                .issueTime(Date.from(ISSUED_AT))
                .expirationTime(Date.from(ISSUED_AT.plusSeconds(600)))
                .claim("reg", "google")
                .claim("state", STATE)
                .claim("nonce", NONCE)
                .claim("code_verifier", VERIFIER)
                .claim("redirect_uri", REDIRECT_URI)
                .apply(change)
                .build()
        return SignedJWT(header, claims).apply { sign(MACSigner(key)) }.serialize()
    }

    private fun key(purpose: AuthKeyPurpose = AuthKeyPurpose.OAUTH_STATE) = keys.keysFor(purpose).first().bytes

    private companion object {
        val ISSUED_AT: Instant = Instant.parse("2026-12-25T00:00:00Z")
        const val REDIRECT_URI = "https://cherryk.kr/api/auth/callback/google"

        // As long as the values Spring generates.
        val STATE = "state-value-".padEnd(43, 's') + "="
        val NONCE = "nonce-value-".padEnd(128, 'n')
        val VERIFIER = "verifier-value-".padEnd(128, 'v')
        val REGISTRATION: ClientRegistration =
            ClientRegistration
                .withRegistrationId("google")
                .clientId("client")
                .clientSecret("secret")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/api/auth/callback/{registrationId}")
                .scope("openid", "email")
                .authorizationUri("https://provider.invalid/authorize")
                .tokenUri("https://provider.invalid/token")
                .build()
    }
}
