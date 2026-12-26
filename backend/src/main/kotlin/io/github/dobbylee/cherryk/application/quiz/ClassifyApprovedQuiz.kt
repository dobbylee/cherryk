package io.github.dobbylee.cherryk.application.quiz

import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.paging.CreatedAtCursor
import io.github.dobbylee.cherryk.domain.paging.CursorPage
import io.github.dobbylee.cherryk.domain.quiz.QuizChoiceContent
import io.github.dobbylee.cherryk.domain.quiz.QuizType
import io.github.dobbylee.cherryk.domain.user.UserLevel
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

/** An approved quiz whose detail tag is missing, with the answers an admin needs to choose one. */
data class UnclassifiedQuiz(
    val id: Long,
    val quizType: QuizType,
    val tag: GrammarTag,
    val category: LearningCategory,
    val errorPattern: ErrorPattern?,
    val difficulty: UserLevel,
    val questionEn: String,
    val sentenceKo: String?,
    val choices: List<QuizChoiceContent>,
    val answerExplanationEn: String,
    val createdAt: Instant,
)

fun interface UnclassifiedQuizRepository {
    fun findApprovedWithoutDetailTag(
        after: CreatedAtCursor?,
        limit: Int,
    ): List<UnclassifiedQuiz>
}

@Service
class ClassifyApprovedQuiz(
    private val quizzes: UnclassifiedQuizRepository,
    private val commands: QuizCommandService,
) {
    @Transactional(readOnly = true)
    fun findUnclassified(
        after: CreatedAtCursor?,
        limit: Int,
    ): CursorPage<UnclassifiedQuiz> =
        CursorPage.of(limit, { CreatedAtCursor(it.createdAt, it.id) }) { quizzes.findApprovedWithoutDetailTag(after, it) }

    fun fill(
        quizId: Long,
        detailTag: DetailTag,
        errorPattern: ErrorPattern?,
    ): QuizClassificationResult.Success =
        when (val result = commands.fillClassification(quizId, detailTag, errorPattern)) {
            is QuizClassificationResult.Success -> result
            is QuizClassificationResult.Failure -> throw result.reason.toApplicationException()
        }
}
