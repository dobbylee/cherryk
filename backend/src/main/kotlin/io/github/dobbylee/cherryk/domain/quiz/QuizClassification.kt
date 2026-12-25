package io.github.dobbylee.cherryk.domain.quiz

import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.categoryOf
import io.github.dobbylee.cherryk.domain.grammar.compatible
import io.github.dobbylee.cherryk.domain.grammar.hasErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.legacyTag

/** What a quiz tests. [tag] is the frozen v1 tag that is part of the quiz identity. */
data class QuizClassification(
    val tag: GrammarTag,
    val detailTag: DetailTag?,
    val errorPattern: ErrorPattern?,
)

class InvalidQuizClassificationException : RuntimeException("Quiz classification is invalid.")

/** Classifies a new quiz. A client that knows only v1 sends [tag] alone. */
fun classifyNewQuiz(
    quizType: QuizType,
    tag: GrammarTag?,
    detailTag: DetailTag?,
    errorPattern: ErrorPattern?,
): QuizClassification =
    if (detailTag != null) {
        classifyByDetailTag(quizType, tag, detailTag, errorPattern)
    } else {
        requireClassification(errorPattern == null)
        classifyByTag(quizType, tag ?: throw InvalidQuizClassificationException())
    }

/**
 * Applies an edit. An edit that names no different value returns the receiver as it is, so
 * a migrated combination and its identity survive clients that always send the stored tag.
 */
fun QuizClassification.edit(
    quizType: QuizType,
    tag: GrammarTag?,
    detailTag: DetailTag?,
    errorPattern: ErrorPattern?,
): QuizClassification {
    if (detailTag == null && errorPattern == null) {
        return if (tag == null || tag == this.tag) this else classifyByTag(quizType, tag)
    }

    val nextDetailTag =
        detailTag ?: this.detailTag ?: throw InvalidQuizClassificationException()
    val next = classifyByDetailTag(quizType, tag, nextDetailTag, errorPattern ?: this.errorPattern)
    val unchanged = next.detailTag == this.detailTag && next.errorPattern == this.errorPattern
    return if (unchanged) this else next
}

/**
 * Fills the missing detail tag of an approved quiz. The tag, the stored category, and a
 * stored pattern are fixed: only a new revision may change them.
 */
fun QuizClassification.fillDetailTag(
    quizType: QuizType,
    storedCategory: LearningCategory?,
    detailTag: DetailTag,
    errorPattern: ErrorPattern?,
): QuizClassification {
    check(this.detailTag == null) { "Quiz already has a detail tag." }
    requireClassification(detailTag.category == (storedCategory ?: categoryOf(null, tag)))
    requireClassification(
        errorPattern == null || this.errorPattern == null || errorPattern == this.errorPattern,
    )
    requireClassification(quizType != QuizType.VOCABULARY || detailTag == DetailTag.WORD_MEANING)
    val filledPattern = this.errorPattern ?: errorPattern.takeIf { detailTag.hasErrorPattern() }
    requireClassification(compatible(tag, detailTag, filledPattern))
    return copy(detailTag = detailTag, errorPattern = filledPattern)
}

private fun classifyByDetailTag(
    quizType: QuizType,
    requestedTag: GrammarTag?,
    detailTag: DetailTag,
    errorPattern: ErrorPattern?,
): QuizClassification {
    val storedPattern = errorPattern.takeIf { detailTag.hasErrorPattern() }
    val tag = legacyTag(detailTag, storedPattern)
    requireClassification(requestedTag == null || compatible(requestedTag, detailTag, storedPattern))
    requireClassification(
        quizType != QuizType.VOCABULARY ||
            (detailTag == DetailTag.WORD_MEANING && tag == GrammarTag.WORD_CHOICE),
    )
    return QuizClassification(tag, detailTag, storedPattern)
}

/** The same rules as V13: a tag that covers several detail tags stays without one. */
private fun classifyByTag(
    quizType: QuizType,
    tag: GrammarTag,
): QuizClassification {
    requireClassification(quizType != QuizType.VOCABULARY || tag == GrammarTag.WORD_CHOICE)
    val detailTag =
        when (tag) {
            GrammarTag.PARTICLE_SUBJECT -> DetailTag.PARTICLE_SUBJECT
            GrammarTag.PARTICLE_TOPIC -> DetailTag.PARTICLE_TOPIC
            GrammarTag.PARTICLE_OBJECT -> DetailTag.PARTICLE_OBJECT
            GrammarTag.PARTICLE_LOCATION -> DetailTag.PARTICLE_LOCATION
            GrammarTag.SPACING -> DetailTag.SPACING
            GrammarTag.SENTENCE_ORDER -> DetailTag.WORD_ORDER
            GrammarTag.UNNATURAL -> DetailTag.NATURALNESS
            GrammarTag.WORD_CHOICE -> DetailTag.WORD_MEANING.takeIf { quizType == QuizType.VOCABULARY }
            GrammarTag.VERB_CONJUGATION,
            GrammarTag.HONORIFIC,
            GrammarTag.MISSING_WORD,
            -> null
        }
    return QuizClassification(
        tag = tag,
        detailTag = detailTag,
        errorPattern = ErrorPattern.OMISSION.takeIf { tag == GrammarTag.MISSING_WORD },
    )
}

private fun requireClassification(valid: Boolean) {
    if (!valid) {
        throw InvalidQuizClassificationException()
    }
}
