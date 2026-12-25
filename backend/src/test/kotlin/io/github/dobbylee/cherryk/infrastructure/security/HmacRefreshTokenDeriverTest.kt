package io.github.dobbylee.cherryk.infrastructure.security

import org.junit.jupiter.api.Test
import java.util.HexFormat
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class HmacRefreshTokenDeriverTest {
    private val previous = ByteArray(32) { 7 }

    @Test
    fun `the next token matches an independently computed value on every call`() {
        val deriver = HmacRefreshTokenDeriver(AuthKeys.parse("k1:$SECRET_A"))

        repeat(2) {
            assertEquals(
                "50e1e3a815709bfd6a6f12708a0c6c1f29e910d44779856716152a5eb2bf3f5e",
                HexFormat.of().formatHex(deriver.nextTokens(previous).single()),
            )
        }
    }

    @Test
    fun `a key change returns the new key's token first and still offers the old one`() {
        val old = HmacRefreshTokenDeriver(AuthKeys.parse("old:$SECRET_A")).nextTokens(previous).single()
        val new = HmacRefreshTokenDeriver(AuthKeys.parse("new:$SECRET_B")).nextTokens(previous).single()

        val both = HmacRefreshTokenDeriver(AuthKeys.parse("new:$SECRET_B,old:$SECRET_A")).nextTokens(previous)

        assertEquals(2, both.size)
        assertContentEquals(new, both[0])
        assertContentEquals(old, both[1])
        assertFalse(new.contentEquals(old))
    }

    @Test
    fun `a token of the wrong length is rejected`() {
        val deriver = HmacRefreshTokenDeriver(AuthKeys.parse("k1:$SECRET_A"))

        listOf(0, 31, 33).forEach { size ->
            assertFailsWith<IllegalArgumentException> { deriver.nextTokens(ByteArray(size)) }
        }
    }
}
