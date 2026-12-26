package io.github.dobbylee.cherryk.domain.paging

import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Base64
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CreatedAtCursorTest {
    @Test
    fun `a cursor survives encoding at the precision PostgreSQL stores`() {
        val cursor = CreatedAtCursor(Instant.parse("2026-12-26T08:43:51.953021Z"), 7001)

        assertEquals(cursor, CreatedAtCursor.decodeOrNull(cursor.encode()))
    }

    @Test
    fun `anything else is rejected`() {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        listOf("", ":", "1", "1:0", "1:-1", "-1:1", "1:1:1", "a:1", "1:99999999999999999999", "1:9999999999999999999")
            .map { encoder.encodeToString(it.toByteArray()) }
            .plus(listOf("not base64!", "1:1"))
            .forEach { assertNull(CreatedAtCursor.decodeOrNull(it), it) }
    }

    @Test
    fun `a page names the next one only when more was found`() {
        fun page(available: Int) =
            CursorPage.of(2, { id: Long -> CreatedAtCursor(Instant.EPOCH, id) }) { limit ->
                (1L..available).take(limit)
            }

        assertEquals(CursorPage(emptyList(), null), page(0))
        assertEquals(CursorPage(listOf(1L, 2L), null), page(2))
        assertEquals(CursorPage(listOf(1L, 2L), CreatedAtCursor(Instant.EPOCH, 2)), page(3))
    }
}
