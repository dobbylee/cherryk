package io.github.dobbylee.cherryk.domain.grammar

/** How the learner's own text differs from the correction. */
enum class ErrorPattern(
    val databaseValue: String,
) {
    OMISSION("omission"),
    ADDITION("addition"),
    SUBSTITUTION("substitution"),
    MISFORMATION("misformation"),
    ;

    companion object {
        fun fromDatabase(value: String): ErrorPattern =
            entries.firstOrNull { it.databaseValue == value }
                ?: throw IllegalArgumentException("Unknown error pattern: $value")
    }
}
