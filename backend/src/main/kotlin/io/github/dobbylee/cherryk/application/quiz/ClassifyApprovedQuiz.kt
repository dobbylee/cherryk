package io.github.dobbylee.cherryk.application.quiz

import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.quiz.QuizChoiceContent
import io.github.dobbylee.cherryk.domain.quiz.QuizType
import io.github.dobbylee.cherryk.domain.user.UserLevel
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.DateTimeException
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Base64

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

data class UnclassifiedQuizPage(
    val quizzes: List<UnclassifiedQuiz>,
    val nextCursor: UnclassifiedQuizCursor?,
)

/** Position in creation order. Ids alone are not chronological because V4 renumbered them. */
data class UnclassifiedQuizCursor(
    val createdAt: Instant,
    val id: Long,
) {
    fun encode(): String {
        val micros = ChronoUnit.MICROS.between(Instant.EPOCH, createdAt)
        return Base64.getUrlEncoder().withoutPadding().encodeToString("$micros:$id".toByteArray())
    }

    companion object {
        fun decodeOrNull(value: String): UnclassifiedQuizCursor? {
            val decoded =
                try {
                    String(Base64.getUrlDecoder().decode(value))
                } catch (exception: IllegalArgumentException) {
                    return null
                }
            val (micros, id) = CURSOR_FORMAT.matchEntire(decoded)?.destructured ?: return null
            return try {
                UnclassifiedQuizCursor(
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

fun interface UnclassifiedQuizRepository {
    fun findApprovedWithoutDetailTag(
        after: UnclassifiedQuizCursor?,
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
        after: UnclassifiedQuizCursor?,
        limit: Int,
    ): UnclassifiedQuizPage {
        val found = quizzes.findApprovedWithoutDetailTag(after, limit + 1)
        val page = found.take(limit)
        return UnclassifiedQuizPage(
            quizzes = page,
            nextCursor =
                page
                    .lastOrNull()
                    ?.takeIf { found.size > limit }
                    ?.let { UnclassifiedQuizCursor(it.createdAt, it.id) },
        )
    }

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

private val CURSOR_FORMAT = Regex("(\\d{1,18}):([1-9]\\d{0,18})")
