package io.github.dobbylee.cherryk.domain.grammar

/** Learner-facing categories, in display order. */
enum class LearningCategory(
    val databaseValue: String,
) {
    PARTICLES("particles"),
    VERB_ENDINGS("verb_endings"),
    WORD_CHOICE("word_choice"),
    SPELLING_SPACING("spelling_spacing"),
    SENTENCE_STRUCTURE("sentence_structure"),
    POLITENESS_STYLE("politeness_style"),
    ;

    companion object {
        fun fromDatabase(value: String): LearningCategory =
            entries.firstOrNull { it.databaseValue == value }
                ?: throw IllegalArgumentException("Unknown learning category: $value")
    }
}
