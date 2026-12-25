package io.github.dobbylee.cherryk.application.quiz

import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.quiz.QuizChoiceContent
import io.github.dobbylee.cherryk.domain.quiz.QuizContent
import io.github.dobbylee.cherryk.domain.quiz.QuizRejectionReason
import io.github.dobbylee.cherryk.domain.quiz.QuizStatus
import io.github.dobbylee.cherryk.domain.quiz.edit
import io.github.dobbylee.cherryk.domain.user.UserLevel
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

data class QuizDraftUpdate(
    val tag: GrammarTag? = null,
    val difficulty: UserLevel? = null,
    val questionEn: String? = null,
    val sentenceKo: String? = null,
    val choices: List<QuizChoiceContent>? = null,
    val answerExplanationEn: String? = null,
    val detailTag: DetailTag? = null,
    val errorPattern: ErrorPattern? = null,
) {
    init {
        require(
            tag != null ||
                difficulty != null ||
                questionEn != null ||
                sentenceKo != null ||
                choices != null ||
                answerExplanationEn != null ||
                detailTag != null ||
                errorPattern != null,
        ) {
            "Quiz draft update must include at least one change."
        }
    }

    fun applyTo(content: QuizContent): QuizContent {
        val classification =
            content.classification.edit(content.quizType, tag, detailTag, errorPattern)
        return QuizContent(
            tag = classification.tag,
            difficulty = difficulty ?: content.difficulty,
            questionEn = questionEn ?: content.questionEn,
            sentenceKo = sentenceKo ?: content.sentenceKo,
            choices = choices ?: content.choices,
            answerExplanationEn = answerExplanationEn ?: content.answerExplanationEn,
            quizType = content.quizType,
            detailTag = classification.detailTag,
            errorPattern = classification.errorPattern,
        )
    }
}

enum class QuizCommandFailure {
    NOT_FOUND,
    NOT_EDITABLE,
    INVALID_REVISION_TARGET,
    INVALID_CLASSIFICATION,
    NOT_APPROVED,
    CLASSIFICATION_ALREADY_SET,
}

sealed interface QuizCommandResult {
    data class Success(
        val quizId: Long,
        val status: QuizStatus,
    ) : QuizCommandResult

    data class Failure(
        val reason: QuizCommandFailure,
    ) : QuizCommandResult
}

sealed interface QuizClassificationResult {
    data class Success(
        val quizId: Long,
        val category: LearningCategory,
        val detailTag: DetailTag,
        val errorPattern: ErrorPattern?,
    ) : QuizClassificationResult

    data class Failure(
        val reason: QuizCommandFailure,
    ) : QuizClassificationResult
}

interface QuizCommandStore {
    fun createDraft(
        content: QuizContent,
        now: Instant,
    ): QuizCommandResult.Success

    fun createDraftIfAbsent(
        content: QuizContent,
        now: Instant,
    ): QuizCommandResult.Success?

    fun prepareDraftBatch(contents: List<QuizContent>)

    fun findNovelDrafts(contents: List<QuizContent>): List<QuizContent>

    fun createRevision(
        approvedQuizId: Long,
        now: Instant,
    ): QuizCommandResult

    fun updateDraft(
        quizId: Long,
        update: QuizDraftUpdate,
        now: Instant,
    ): QuizCommandResult

    fun approveDraft(
        quizId: Long,
        now: Instant,
    ): QuizCommandResult

    fun confirmDraft(quizId: Long): QuizCommandResult

    fun rejectDraft(
        quizId: Long,
        reason: QuizRejectionReason?,
        now: Instant,
    ): QuizCommandResult

    fun fillClassification(
        quizId: Long,
        detailTag: DetailTag,
        errorPattern: ErrorPattern?,
    ): QuizClassificationResult
}

class QuizDuplicateException :
    RuntimeException("A quiz with the same content or learning target already exists.")

data class CreatedQuizDraft(
    val content: QuizContent,
    val result: QuizCommandResult.Success,
)

internal class QuizReviewRollbackException(
    val failure: QuizCommandResult.Failure,
) : RuntimeException("Quiz review transaction was rejected.")

@Service
class QuizCommandService(
    private val store: QuizCommandStore,
) {
    @Transactional
    fun createDraft(
        content: QuizContent,
        now: Instant,
    ): QuizCommandResult.Success = store.createDraft(content, now)

    @Transactional
    fun createDrafts(
        contents: List<QuizContent>,
        now: Instant,
    ): List<CreatedQuizDraft> {
        store.prepareDraftBatch(contents)
        return contents.mapNotNull { content ->
            store.createDraftIfAbsent(content, now)?.let { created ->
                CreatedQuizDraft(content = content, result = created)
            }
        }
    }

    @Transactional(readOnly = true)
    fun findNovelDrafts(contents: List<QuizContent>): List<QuizContent> =
        store.findNovelDrafts(contents)

    @Transactional
    fun createRevision(
        approvedQuizId: Long,
        now: Instant,
    ): QuizCommandResult = store.createRevision(approvedQuizId, now)

    @Transactional
    fun updateDraft(
        quizId: Long,
        update: QuizDraftUpdate,
        now: Instant,
    ): QuizCommandResult = store.updateDraft(quizId, update, now)

    @Transactional
    fun approveDraft(
        quizId: Long,
        now: Instant,
    ): QuizCommandResult = store.approveDraft(quizId, now)

    @Transactional
    fun reviewDraft(
        quizId: Long,
        update: QuizDraftUpdate?,
        requestedStatus: QuizStatus?,
        now: Instant,
    ): QuizCommandResult {
        val reviewed =
            update
                ?.let { store.updateDraft(quizId, it, now) }
                ?: store.confirmDraft(quizId)
        if (reviewed is QuizCommandResult.Failure) {
            return reviewed
        }
        if (requestedStatus != QuizStatus.APPROVED) {
            return reviewed
        }

        return when (val approved = store.approveDraft(quizId, now)) {
            is QuizCommandResult.Success -> approved
            is QuizCommandResult.Failure -> throw QuizReviewRollbackException(approved)
        }
    }

    @Transactional
    fun rejectDraft(
        quizId: Long,
        reason: QuizRejectionReason?,
        now: Instant,
    ): QuizCommandResult = store.rejectDraft(quizId, reason, now)

    /** Fills the missing detail tag of an approved quiz without changing its content. */
    @Transactional
    fun fillClassification(
        quizId: Long,
        detailTag: DetailTag,
        errorPattern: ErrorPattern?,
    ): QuizClassificationResult = store.fillClassification(quizId, detailTag, errorPattern)
}
