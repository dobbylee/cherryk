package io.github.dobbylee.cherryk.application.auth

import org.junit.jupiter.api.Test
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RefreshTokenTest {
    @Test
    fun `generated tokens round trip through the cookie value`() {
        val token = RefreshToken.generate(SecureRandom())
        val parsed = assertNotNull(RefreshToken.parse(token.encode()))

        assertEquals(43, token.encode().length)
        assertContentEquals(token.copyBytes(), parsed.copyBytes())
        assertContentEquals(MessageDigest.getInstance("SHA-256").digest(token.copyBytes()), parsed.sha256())
        assertNotEquals(token.encode(), RefreshToken.generate(SecureRandom()).encode())
    }

    @Test
    fun `malformed cookie values are rejected without an exception`() {
        val valid = RefreshToken.fromBytes(ByteArray(32)).encode()
        listOf(
            "",
            valid.dropLast(1),
            "$valid=",
            valid.dropLast(1) + "*",
            valid.dropLast(1) + "+",
            // Decodes to the same bytes but is not the value that was issued.
            valid.dropLast(1) + "B",
        ).forEach { assertNull(RefreshToken.parse(it), it) }
    }

    @Test
    fun `the token value never appears in text output`() {
        val token = RefreshToken.fromBytes(ByteArray(32) { it.toByte() })
        val session = SessionOwner(sessionId = 1, userId = 2)

        listOf(
            token,
            SignInResult.SignedIn(session, token),
            RefreshResult.Rotated(session, token),
            RefreshResult.Repeated(session, token),
        ).forEach { assertFalse(token.encode() in it.toString(), it::class.simpleName) }
        assertEquals("RefreshToken(redacted)", token.toString())
        assertEquals(
            "A refresh token must be 32 bytes.",
            assertFailsWith<IllegalArgumentException> { RefreshToken.fromBytes(ByteArray(31)) }.message,
        )
    }
}
