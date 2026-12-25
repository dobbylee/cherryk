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
import io.github.dobbylee.cherryk.application.auth.VerifiedAccessToken
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.slf4j.LoggerFactory
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.Base64
import java.util.Date
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JwtAccessTokensTest {
    private val keys = AuthKeys.parse("k1:$SECRET_A")
    private val subject = VerifiedAccessToken(userId = 42, sessionId = 7)

    @Test
    fun `an issued token carries only the agreed header and claims`() {
        val token = SignedJWT.parse(issue(keys, ISSUED_AT.plusMillis(900)))

        assertEquals(mapOf<String, Any>("alg" to "HS256", "typ" to "at+jwt", "kid" to "k1"), token.header.toJSONObject())
        assertEquals(
            mapOf<String, Any>(
                "iss" to "https://cherryk.kr",
                "aud" to "cherryk-api",
                "sub" to "42",
                "sid" to "7",
                "iat" to ISSUED_AT.epochSecond,
                "exp" to ISSUED_AT.epochSecond + 900,
            ),
            token.jwtClaimsSet.toJSONObject(),
        )
        assertEquals(subject, verify(token.serialize()))
    }

    @Test
    fun `a token is accepted until its expiry and rejected from that instant`() {
        val token = issue(keys)

        assertEquals(subject, verify(token, now = EXPIRES_AT.minusNanos(1)))
        assertNull(verify(token, now = EXPIRES_AT))
        assertNull(verify(token, now = EXPIRES_AT.plusNanos(1)))
    }

    @Test
    fun `a correctly signed token is rejected when one claim is wrong`() {
        assertEquals(subject, verify(forge()))

        mapOf(
            "exp missing" to forge { expirationTime(null) },
            "issuer missing" to forge { issuer(null) },
            "other issuer" to forge { issuer("https://preview.cherryk.kr") },
            "audience missing" to forge { audience(null as String?) },
            "other audience" to forge { audience("cherryk-oauth") },
            "subject missing" to forge { subject(null) },
            "subject not an id" to forge { subject("abc") },
            "subject signed" to forge { subject("+42") },
            "subject zero" to forge { subject("0") },
            "subject too large" to forge { subject("9223372036854775808") },
            "session missing" to forge { claim("sid", null) },
            "session not text" to forge { claim("sid", 7) },
            "session not an id" to forge { claim("sid", "7 ") },
        ).forEach { (case, token) -> assertNull(verify(token), case) }
    }

    @Test
    fun `a token of another type is rejected`() {
        listOf(null, "JWT", "cherryk-oauth+jwt").forEach { type ->
            assertNull(verify(forge(type = type)), "typ=$type")
        }
    }

    @Test
    fun `unsigned, re-signed, and unknown keys are rejected`() {
        val valid = issue(keys)
        val (header, payload, signature) = valid.split('.')
        val unsigned = PlainJWT(SignedJWT.parse(valid).jwtClaimsSet).serialize()
        val noneHeader = base64Url("""{"alg":"none","typ":"at+jwt","kid":"k1"}""")
        val otherPayload = base64Url(String(Base64.getUrlDecoder().decode(payload)).replace("\"42\"", "\"1\""))

        mapOf(
            "alg none" to unsigned,
            "alg none with the access type" to "$noneHeader.$payload.",
            "alg none with a signature" to "$noneHeader.$payload.$signature",
            "changed payload" to "$header.$otherPayload.$signature",
            "unknown kid" to forge(kid = "k2"),
            "known kid with another secret" to forge(key = accessKey(AuthKeys.parse("k1:$SECRET_B"))),
            "HS384" to forge(algorithm = JWSAlgorithm.HS384, key = accessKey(keys) + accessKey(keys)),
        ).forEach { (case, token) -> assertNull(verify(token), case) }
    }

    @Test
    fun `a key of another purpose or the configured secret itself cannot sign`() {
        mapOf(
            "oauth state" to keys.keysFor(AuthKeyPurpose.OAUTH_STATE).single().bytes,
            "refresh rotation" to keys.keysFor(AuthKeyPurpose.REFRESH_ROTATION).single().bytes,
            "configured secret" to Base64.getUrlDecoder().decode(SECRET_A),
        ).forEach { (case, key) -> assertNull(verify(forge(key = key)), case) }
    }

    @Test
    fun `malformed tokens are rejected`() {
        val (header, payload, signature) = issue(keys).split('.')

        listOf(
            "",
            " ",
            "a.b.c",
            "$header.$payload",
            "$header.$payload.",
            "$header..$signature",
            "$header.$payload.$signature.$signature.$signature",
            "${base64Url("[]")}.$payload.$signature",
            forge(key = accessKey(keys)).dropLast(1),
        ).forEach { assertNull(verify(it), it) }
    }

    @Test
    fun `a key change accepts old tokens until the old key is removed`() {
        val both = AuthKeys.parse("new:$SECRET_B,old:$SECRET_A")
        val oldToken = issue(AuthKeys.parse("old:$SECRET_A"))
        val newToken = issue(both)

        assertEquals("new", SignedJWT.parse(newToken).header.keyID)
        assertEquals(subject, verify(oldToken, both))
        assertEquals(subject, verify(newToken, both))
        assertNull(verify(oldToken, AuthKeys.parse("new:$SECRET_B")))
        assertEquals(subject, verify(newToken, AuthKeys.parse("new:$SECRET_B")))
    }

    @Test
    @ExtendWith(OutputCaptureExtension::class)
    fun `tokens and keys stay out of string forms and trace logs`(output: CapturedOutput) {
        val issued = JwtAccessTokenIssuer(keys, clockAt(ISSUED_AT)).issue(42, 7)
        assertEquals("IssuedAccessToken(redacted)", "$issued")
        val (header, payload, signature) = issued.value.split('.')

        val logger = LoggerFactory.getLogger("org.springframework.security.oauth2") as Logger
        val previousLevel = logger.level
        logger.level = Level.TRACE
        try {
            verify(issued.value)
            verify(issued.value, now = EXPIRES_AT)
            verify("$header.$payload")
            verify("$header.$payload.AAAA")
            verify("$payload.$header.$signature")
            verify(forge(kid = "k2"))
        } finally {
            logger.level = previousLevel
        }

        assertTrue(output.all.contains("Failed to process JWT"), "trace logging was not captured")
        val accessKey = accessKey(keys)
        listOf(header, payload, signature, SECRET_A, base64Url(accessKey)).forEach {
            assertFalse(output.all.contains(it))
        }
    }

    private fun issue(
        keys: AuthKeys,
        now: Instant = ISSUED_AT,
    ) = JwtAccessTokenIssuer(keys, clockAt(now)).issue(userId = 42, sessionId = 7).value

    private fun verify(
        token: String,
        keys: AuthKeys = this.keys,
        now: Instant = ISSUED_AT,
    ) = JwtAccessTokenVerifier(keys, clockAt(now)).verify(token)

    /** A valid token unless an argument changes it. */
    private fun forge(
        type: String? = "at+jwt",
        kid: String = "k1",
        algorithm: JWSAlgorithm = JWSAlgorithm.HS256,
        key: ByteArray = accessKey(keys),
        change: JWTClaimsSet.Builder.() -> Unit = {},
    ): String {
        val header = JWSHeader.Builder(algorithm).keyID(kid).type(type?.let(::JOSEObjectType)).build()
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer("https://cherryk.kr")
                .audience("cherryk-api")
                .subject("42")
                .claim("sid", "7")
                .issueTime(Date.from(ISSUED_AT))
                .expirationTime(Date.from(EXPIRES_AT))
                .apply(change)
                .build()
        return SignedJWT(header, claims).apply { sign(MACSigner(key)) }.serialize()
    }

    private fun accessKey(keys: AuthKeys) = keys.keysFor(AuthKeyPurpose.ACCESS_JWT).first().bytes

    private fun clockAt(instant: Instant) = Clock.fixed(instant, ZoneOffset.UTC)

    private fun base64Url(value: String) = base64Url(value.toByteArray())

    private fun base64Url(value: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(value)

    private companion object {
        val ISSUED_AT: Instant = Instant.parse("2026-12-25T00:00:00Z")
        val EXPIRES_AT: Instant = ISSUED_AT.plus(Duration.ofMinutes(15))
    }
}
