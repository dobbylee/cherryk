package io.github.dobbylee.cherryk.application.correction

import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.legacyTag
import io.github.dobbylee.cherryk.domain.user.UserLevel

data class CorrectionProviderInput(
    val text: String,
    val level: UserLevel,
)

data class CorrectionMistake(
    val detailTag: DetailTag,
    /** NULL when the four patterns do not apply, such as for spacing. */
    val errorPattern: ErrorPattern?,
    val originalPart: String,
    val correctedPart: String,
    val explanationEn: String,
    val severity: MistakeSeverity,
) {
    val category: LearningCategory
        get() = detailTag.category

    val tag: GrammarTag
        get() = legacyTag(detailTag, errorPattern)
}

data class CorrectionResult(
    val correctedText: String,
    val explanationEn: String,
    val mistakes: List<CorrectionMistake>,
)

fun interface CorrectionProvider {
    fun correct(input: CorrectionProviderInput): CorrectionResult
}

class CorrectionProviderException(
    val code: String,
    message: String,
    internal val retryable: Boolean = false,
) : RuntimeException(message)
