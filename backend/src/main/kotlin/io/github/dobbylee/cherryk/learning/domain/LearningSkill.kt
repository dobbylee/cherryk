package io.github.dobbylee.cherryk.learning.domain

import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import java.time.Instant

enum class SkillState(
    val value: String,
) {
    NOT_ENOUGH_DATA("not_enough_data"),
    NEEDS_WORK("needs_work"),
    IMPROVING("improving"),
    STRONG("strong"),
    ;

    companion object {
        /** Integers only, so that rounding can never decide. */
        fun of(
            evidenceCount: Int,
            correctCount: Int,
        ): SkillState =
            when {
                evidenceCount < 3 -> NOT_ENOUGH_DATA
                evidenceCount >= 5 && 10 * correctCount >= 8 * evidenceCount -> STRONG
                10 * correctCount >= 5 * evidenceCount -> IMPROVING
                else -> NEEDS_WORK
            }
    }
}

/**
 * How a learner did lately in one category. Evidence is the last answer to each quiz and one
 * mistake for each correction with mistakes of the category, the latest ten of them together.
 */
data class LearningSkill(
    val category: LearningCategory,
    val evidenceCount: Int = 0,
    val correctCount: Int = 0,
    /** All corrections with mistakes of the category, not only the latest. */
    val writingCount: Int = 0,
    val lastEvidenceAt: Instant? = null,
) {
    val state: SkillState = SkillState.of(evidenceCount, correctCount)

    companion object {
        const val MAX_EVIDENCE = 10
    }
}
