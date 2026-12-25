package io.github.dobbylee.cherryk.application.quiz

import io.github.dobbylee.cherryk.domain.quiz.QuizRejectionReason
import io.github.dobbylee.cherryk.domain.quiz.QuizStatus
import org.springframework.stereotype.Service
import java.time.Clock

@Service
class ReviewQuizDraft(
    private val commands: QuizCommandService,
    private val clock: Clock,
) {
    fun updateDraft(
        quizId: Long,
        update: AdminQuizUpdate,
    ): QuizCommandResult.Success {
        val result =
            try {
                commands.reviewDraft(
                    quizId = quizId,
                    update = update.contentUpdate(),
                    requestedStatus = update.status,
                    now = clock.instant(),
                )
            } catch (exception: QuizReviewRollbackException) {
                exception.failure
            } catch (exception: QuizDuplicateException) {
                throw AdminQuizApplicationException(
                    code = "quiz_duplicate",
                    message = "A quiz with the same content or learning target already exists.",
                )
            }

        return result.requireSuccess()
    }

    fun rejectDraft(
        quizId: Long,
        reason: QuizRejectionReason?,
    ): Long {
        return when (val result = commands.rejectDraft(quizId, reason, clock.instant())) {
            is QuizCommandResult.Success -> result.quizId
            is QuizCommandResult.Failure ->
                throw AdminQuizApplicationException(
                    code = "quiz_not_found",
                    message = "Quiz draft was not found.",
                )
        }
    }

    private fun QuizCommandResult.requireSuccess(): QuizCommandResult.Success =
        when (this) {
            is QuizCommandResult.Success -> this
            is QuizCommandResult.Failure -> throw reason.toApplicationException()
        }
}

internal fun QuizCommandFailure.toApplicationException(): AdminQuizApplicationException =
    when (this) {
        QuizCommandFailure.NOT_FOUND ->
            AdminQuizApplicationException(
                code = "quiz_not_found",
                message = "Quiz was not found.",
            )
        QuizCommandFailure.NOT_EDITABLE ->
            AdminQuizApplicationException(
                code = "quiz_not_editable",
                message = "Quiz is not an editable draft.",
            )
        QuizCommandFailure.INVALID_REVISION_TARGET ->
            AdminQuizApplicationException(
                code = "quiz_revision_invalid",
                message = "Quiz revision target is not available.",
            )
        QuizCommandFailure.INVALID_CLASSIFICATION ->
            AdminQuizApplicationException(
                code = "invalid_request",
                message = "Quiz classification is invalid.",
            )
        QuizCommandFailure.NOT_APPROVED ->
            AdminQuizApplicationException(
                code = "quiz_not_approved",
                message = "Quiz is not approved.",
            )
        QuizCommandFailure.CLASSIFICATION_ALREADY_SET ->
            AdminQuizApplicationException(
                code = "classification_already_set",
                message = "Quiz already has a detail tag.",
            )
    }
