package io.github.dobbylee.cherryk.infrastructure.security

import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.HexFormat
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthKeysTest {
    @Test
    fun `keys for each purpose match independently computed values`() {
        val keys = AuthKeys.parse("k1:$SECRET_A")

        assertEquals(
            mapOf(
                AuthKeyPurpose.ACCESS_JWT to "126710939558b77fba43372e777c6cc4ec9e8ac90485ca910362f65593caac3f",
                AuthKeyPurpose.OAUTH_STATE to "034b3837340d1bbdbc65aab0c803f955f22d71f1aa8517890e77ec2042354476",
                AuthKeyPurpose.REFRESH_ROTATION to "a4194ae6338454ade2edbd069db5c332983ec545c909e5644755b0e7d6c2b6cf",
            ),
            AuthKeyPurpose.entries.associateWith { HexFormat.of().formatHex(keys.keysFor(it).single().bytes) },
        )
    }

    @Test
    fun `configured order is kept with the signing key first`() {
        val keys = AuthKeys.parse("k2027a:$SECRET_B,k2026a:$SECRET_A")

        assertEquals(listOf("k2027a", "k2026a"), keys.keysFor(AuthKeyPurpose.ACCESS_JWT).map { it.name })
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "  ",
            SECRET_A,
            ":$SECRET_A",
            "Upper:$SECRET_A",
            "seventeen-letters:$SECRET_A",
            "$SECRET_A:$SECRET_A",
            "k1:",
            "k1: $SECRET_A",
            "k1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHg",
            "k1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8g",
            "k1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwd+/8",
            "k1:$SECRET_A,",
            "k1:$SECRET_A,k1:$SECRET_B",
        ],
    )
    fun `malformed configuration is rejected without repeating it`(configured: String) {
        val error = assertFailsWith<IllegalArgumentException> { AuthKeys.parse(configured) }

        val message = error.message.orEmpty()
        // A decoder message would quote the character it could not read.
        assertTrue(message.startsWith("CHERRYK_AUTH_KEYS "))
        assertFalse(message.contains("AAECAwQF"))
        assertFalse(message.contains("ICEiIyQl"))
        assertNull(error.cause)
    }

    @Test
    fun `string forms never include key material`() {
        val keys = AuthKeys.parse("k1:$SECRET_A")

        assertEquals("AuthKeys(redacted)", "$keys")
        assertEquals("PurposeKey(redacted)", "${keys.keysFor(AuthKeyPurpose.ACCESS_JWT).single()}")
    }
}

// Bytes 0..31 and 32..63.
internal const val SECRET_A = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8"
internal const val SECRET_B = "ICEiIyQlJicoKSorLC0uLzAxMjM0NTY3ODk6Ozw9Pj8"
