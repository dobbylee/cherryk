package io.github.dobbylee.cherryk.domain.grammar

/** The frozen v1 tag stored next to a detailed classification. */
fun legacyTag(
    detailTag: DetailTag,
    errorPattern: ErrorPattern?,
): GrammarTag =
    if (detailTag.category == LearningCategory.WORD_CHOICE && errorPattern == ErrorPattern.OMISSION) {
        GrammarTag.MISSING_WORD
    } else {
        detailTag.baseLegacyTag
    }

/** The four patterns do not describe spacing, word order, or naturalness. */
fun DetailTag.hasErrorPattern(): Boolean =
    this != DetailTag.SPACING && this != DetailTag.WORD_ORDER && this != DetailTag.NATURALNESS

/** Always resolves, so rows without a stored classification still have a category. */
fun categoryOf(
    detailTag: DetailTag?,
    tag: GrammarTag,
): LearningCategory = detailTag?.category ?: categoryOf(tag)

private fun categoryOf(tag: GrammarTag): LearningCategory =
    when (tag) {
        GrammarTag.PARTICLE_SUBJECT,
        GrammarTag.PARTICLE_TOPIC,
        GrammarTag.PARTICLE_OBJECT,
        GrammarTag.PARTICLE_LOCATION,
        -> LearningCategory.PARTICLES
        GrammarTag.VERB_CONJUGATION -> LearningCategory.VERB_ENDINGS
        GrammarTag.WORD_CHOICE,
        GrammarTag.MISSING_WORD,
        -> LearningCategory.WORD_CHOICE
        GrammarTag.SPACING -> LearningCategory.SPELLING_SPACING
        GrammarTag.SENTENCE_ORDER -> LearningCategory.SENTENCE_STRUCTURE
        GrammarTag.HONORIFIC,
        GrammarTag.UNNATURAL,
        -> LearningCategory.POLITENESS_STYLE
    }

/** Whether a stored legacy tag may appear with this detail tag and pattern. */
fun compatible(
    tag: GrammarTag,
    detailTag: DetailTag?,
    errorPattern: ErrorPattern?,
): Boolean =
    detailTag == null ||
        tag == legacyTag(detailTag, errorPattern) ||
        // V13 keeps missing_word on rows whose missing part is a particle.
        (
            tag == GrammarTag.MISSING_WORD &&
                detailTag.category == LearningCategory.PARTICLES &&
                errorPattern == ErrorPattern.OMISSION
        )
