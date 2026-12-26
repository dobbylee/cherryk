package io.github.dobbylee.cherryk.presentation.paging

import io.github.dobbylee.cherryk.domain.paging.CreatedAtCursor
import io.github.dobbylee.cherryk.presentation.toPositiveLongOrNull

data class PageParameters(
    val after: CreatedAtCursor?,
    val limit: Int,
) {
    companion object {
        private const val DEFAULT_LIMIT = 20
        private const val MAX_LIMIT = 50

        /** Null when either value is present but unusable. */
        fun parseOrNull(
            cursor: String?,
            limit: String?,
        ): PageParameters? {
            val after = cursor?.let { CreatedAtCursor.decodeOrNull(it) ?: return null }
            val size = limit?.let { value -> value.toPositiveLongOrNull()?.takeIf { it <= MAX_LIMIT } ?: return null }
            return PageParameters(after, size?.toInt() ?: DEFAULT_LIMIT)
        }
    }
}
