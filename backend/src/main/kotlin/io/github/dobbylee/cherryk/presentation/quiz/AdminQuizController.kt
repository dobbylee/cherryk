package io.github.dobbylee.cherryk.presentation.quiz

import io.github.dobbylee.cherryk.application.quiz.AdminQuizApplicationException
import io.github.dobbylee.cherryk.application.quiz.ClassifyApprovedQuiz
import io.github.dobbylee.cherryk.application.quiz.GenerateQuizDrafts
import io.github.dobbylee.cherryk.application.quiz.GetQuizInventory
import io.github.dobbylee.cherryk.application.quiz.ReviewQuizDraft
import io.github.dobbylee.cherryk.application.quiz.UnclassifiedQuizCursor
import io.github.dobbylee.cherryk.domain.quiz.QuizRejectionReason
import org.springframework.http.MediaType
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode

@RestController
@RequestMapping("/api/v1/admin/quizzes")
class AdminQuizController(
    private val inventory: GetQuizInventory,
    private val generator: GenerateQuizDrafts,
    private val review: ReviewQuizDraft,
    private val classifier: ClassifyApprovedQuiz,
) {
    @GetMapping(
        "/tag-counts",
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    fun getTagCounts(): AdminQuizTagCountsResponse {
        val counts =
            try {
                inventory.getTagCounts()
            } catch (exception: RuntimeException) {
                throw AdminQuizUnavailableException("Quiz counts are unavailable.", exception)
            }
        return AdminQuizTagCountsResponse(
            tagCounts = counts.map(AdminQuizTagCountResponse::from),
        )
    }

    @PostMapping(
        "/generate-drafts",
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    fun generateDrafts(
        @RequestBody payload: JsonNode,
    ): AdminQuizDraftGenerationResponse {
        val request =
            AdminQuizDraftCreateRequest.fromJson(payload)
                ?: throw AdminQuizInvalidRequestException("Quiz draft request is invalid.")
        val drafts =
            try {
                generator.generateDrafts(request.toApplicationRequest())
            } catch (exception: AdminQuizApplicationException) {
                throw exception
            } catch (exception: RuntimeException) {
                throw AdminQuizUnavailableException(
                    "Quiz draft generation is unavailable.",
                    exception,
                )
            }
        return AdminQuizDraftGenerationResponse(
            drafts = drafts.map(AdminQuizDraftResponse::from),
        )
    }

    @PatchMapping(
        "/{id}",
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    fun updateDraft(
        @PathVariable id: String,
        @RequestBody payload: JsonNode,
    ): AdminQuizUpdateResponse {
        val quizId = id.toPositiveLongOrNull() ?: throw invalidQuizId()
        val request =
            AdminQuizUpdateRequest.fromJson(payload)
                ?: throw AdminQuizInvalidRequestException("Quiz update request is invalid.")
        val updated =
            try {
                review.updateDraft(quizId, request.toApplicationUpdate())
            } catch (exception: AdminQuizApplicationException) {
                throw exception
            } catch (exception: RuntimeException) {
                throw AdminQuizUnavailableException("Quiz update is unavailable.", exception)
            }
        return AdminQuizUpdateResponse(
            quiz = AdminQuizStatusResponse.from(updated),
        )
    }

    @DeleteMapping(
        "/{id}",
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    fun rejectDraft(
        @PathVariable id: String,
        @RequestParam(name = "reason", required = false) reason: String?,
    ): AdminQuizDeleteResponse {
        val quizId = id.toPositiveLongOrNull() ?: throw invalidQuizId()
        val rejectionReason =
            reason?.let {
                QuizRejectionReason.fromDatabaseOrNull(it)
                    ?: throw AdminQuizInvalidRequestException("Quiz rejection reason is invalid.")
            }
        val deletedId =
            try {
                review.rejectDraft(quizId, rejectionReason)
            } catch (exception: AdminQuizApplicationException) {
                throw exception
            } catch (exception: RuntimeException) {
                throw AdminQuizUnavailableException("Quiz deletion is unavailable.", exception)
            }
        return AdminQuizDeleteResponse(deletedQuizId = deletedId.toString())
    }

    @GetMapping(
        "/unclassified",
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    fun getUnclassifiedQuizzes(
        @RequestParam(name = "cursor", required = false) cursor: String?,
        @RequestParam(name = "limit", required = false) limit: String?,
    ): AdminUnclassifiedQuizzesResponse {
        val after =
            cursor?.let {
                UnclassifiedQuizCursor.decodeOrNull(it)
                    ?: throw AdminQuizInvalidRequestException("Quiz list cursor is invalid.")
            }
        val pageSize =
            if (limit == null) {
                DEFAULT_UNCLASSIFIED_LIMIT
            } else {
                limit
                    .toPositiveLongOrNull()
                    ?.takeIf { it <= MAX_UNCLASSIFIED_LIMIT }
                    ?.toInt()
                    ?: throw AdminQuizInvalidRequestException("Quiz list limit is invalid.")
            }
        val page =
            try {
                classifier.findUnclassified(after, pageSize)
            } catch (exception: RuntimeException) {
                throw AdminQuizUnavailableException("Unclassified quizzes are unavailable.", exception)
            }
        return AdminUnclassifiedQuizzesResponse.from(page)
    }

    @PatchMapping(
        "/{id}/classification",
        produces = [MediaType.APPLICATION_JSON_VALUE],
    )
    fun fillClassification(
        @PathVariable id: String,
        @RequestBody payload: JsonNode,
    ): AdminQuizClassificationResponse {
        val quizId = id.toPositiveLongOrNull() ?: throw invalidQuizId()
        val request =
            AdminQuizClassificationRequest.fromJson(payload)
                ?: throw AdminQuizInvalidRequestException("Quiz classification request is invalid.")
        val classified =
            try {
                classifier.fill(quizId, request.detailTag, request.errorPattern)
            } catch (exception: AdminQuizApplicationException) {
                throw exception
            } catch (exception: RuntimeException) {
                throw AdminQuizUnavailableException("Quiz classification is unavailable.", exception)
            }
        return AdminQuizClassificationResponse(
            quiz = AdminQuizClassificationResultResponse.from(classified),
        )
    }

    private fun invalidQuizId() = AdminQuizInvalidRequestException("Quiz id is invalid.")
}

class AdminQuizInvalidRequestException(
    message: String,
) : RuntimeException(message)

class AdminQuizUnavailableException(
    val publicMessage: String,
    cause: Throwable,
) : RuntimeException(publicMessage, cause)

private fun String.toPositiveLongOrNull(): Long? =
    takeIf { it.matches(POSITIVE_LONG) }?.toLongOrNull()?.takeIf { it > 0 }

private val POSITIVE_LONG = Regex("[1-9]\\d*")
private const val DEFAULT_UNCLASSIFIED_LIMIT = 20
private const val MAX_UNCLASSIFIED_LIMIT = 50
