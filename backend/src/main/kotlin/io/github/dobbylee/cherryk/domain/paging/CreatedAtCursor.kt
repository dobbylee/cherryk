package io.github.dobbylee.cherryk.domain.paging

import java.time.DateTimeException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64

/** Position in creation order. Ids alone are not chronological because V4 renumbered them. */
data class CreatedAtCursor(
    val createdAt: Instant,
    val id: Long,
) {
    fun encode(): String {
        val micros = ChronoUnit.MICROS.between(Instant.EPOCH, createdAt)
        return Base64.getUrlEncoder().withoutPadding().encodeToString("$micros:$id".toByteArray())
    }

    companion object {
        private val FORMAT = Regex("(\\d{1,18}):([1-9]\\d{0,18})")

        fun decodeOrNull(value: String): CreatedAtCursor? {
            val decoded =
                try {
                    String(Base64.getUrlDecoder().decode(value))
                } catch (exception: IllegalArgumentException) {
                    return null
                }
            val (micros, id) = FORMAT.matchEntire(decoded)?.destructured ?: return null
            return try {
                CreatedAtCursor(
                    createdAt = Instant.EPOCH.plus(micros.toLong(), ChronoUnit.MICROS),
                    id = id.toLong(),
                )
            } catch (exception: NumberFormatException) {
                null
            } catch (exception: DateTimeException) {
                null
            }
        }
    }
}

data class CursorPage<T>(
    val items: List<T>,
    val nextCursor: CreatedAtCursor?,
) {
    companion object {
        /** [fetch] gets one more than [limit], which shows whether another page follows. */
        fun <T> of(
            limit: Int,
            cursor: (T) -> CreatedAtCursor,
            fetch: (Int) -> List<T>,
        ): CursorPage<T> {
            val found = fetch(limit + 1)
            val items = found.take(limit)
            return CursorPage(items, items.lastOrNull()?.takeIf { found.size > limit }?.let(cursor))
        }
    }
}
