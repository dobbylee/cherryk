package io.github.dobbylee.cherryk.domain.grammar

/**
 * Internal tag for what was wrong. Some codes equal a [GrammarTag] code but mean something
 * narrower, so the two types stay separate.
 */
enum class DetailTag(
    val databaseValue: String,
    val category: LearningCategory,
    internal val baseLegacyTag: GrammarTag,
) {
    PARTICLE_SUBJECT("particle_subject", LearningCategory.PARTICLES, GrammarTag.PARTICLE_SUBJECT),
    PARTICLE_TOPIC("particle_topic", LearningCategory.PARTICLES, GrammarTag.PARTICLE_TOPIC),
    PARTICLE_OBJECT("particle_object", LearningCategory.PARTICLES, GrammarTag.PARTICLE_OBJECT),
    PARTICLE_LOCATION("particle_location", LearningCategory.PARTICLES, GrammarTag.PARTICLE_LOCATION),

    // No legacy tag fits; the closest one keeps the v1 contract valid.
    PARTICLE_OTHER("particle_other", LearningCategory.PARTICLES, GrammarTag.PARTICLE_TOPIC),
    ENDING_TENSE("ending_tense", LearningCategory.VERB_ENDINGS, GrammarTag.VERB_CONJUGATION),
    ENDING_CONNECTIVE("ending_connective", LearningCategory.VERB_ENDINGS, GrammarTag.VERB_CONJUGATION),
    ENDING_FINAL("ending_final", LearningCategory.VERB_ENDINGS, GrammarTag.VERB_CONJUGATION),
    ENDING_ADNOMINAL("ending_adnominal", LearningCategory.VERB_ENDINGS, GrammarTag.VERB_CONJUGATION),
    CONJUGATION_FORM("conjugation_form", LearningCategory.VERB_ENDINGS, GrammarTag.VERB_CONJUGATION),
    WORD_MEANING("word_meaning", LearningCategory.WORD_CHOICE, GrammarTag.WORD_CHOICE),
    WORD_COLLOCATION("word_collocation", LearningCategory.WORD_CHOICE, GrammarTag.WORD_CHOICE),

    // No legacy tag fits; the closest one keeps the v1 contract valid.
    SPELLING("spelling", LearningCategory.SPELLING_SPACING, GrammarTag.WORD_CHOICE),
    SPACING("spacing", LearningCategory.SPELLING_SPACING, GrammarTag.SPACING),
    WORD_ORDER("word_order", LearningCategory.SENTENCE_STRUCTURE, GrammarTag.SENTENCE_ORDER),
    HONORIFIC_SUBJECT("honorific_subject", LearningCategory.POLITENESS_STYLE, GrammarTag.HONORIFIC),
    SPEECH_LEVEL("speech_level", LearningCategory.POLITENESS_STYLE, GrammarTag.HONORIFIC),
    NATURALNESS("naturalness", LearningCategory.POLITENESS_STYLE, GrammarTag.UNNATURAL),
    ;

    companion object {
        fun fromDatabase(value: String): DetailTag =
            entries.firstOrNull { it.databaseValue == value }
                ?: throw IllegalArgumentException("Unknown detail tag: $value")
    }
}
