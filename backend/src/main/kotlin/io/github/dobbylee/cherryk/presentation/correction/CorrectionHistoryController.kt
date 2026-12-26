package io.github.dobbylee.cherryk.presentation.correction

import io.github.dobbylee.cherryk.application.auth.AccountPresence
import io.github.dobbylee.cherryk.application.auth.whileExists
import io.github.dobbylee.cherryk.application.correction.CorrectionHistoryService
import io.github.dobbylee.cherryk.application.correction.CorrectionSummary
import io.github.dobbylee.cherryk.application.correction.SavedCorrection
import io.github.dobbylee.cherryk.application.correction.SavedMistake
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.paging.CursorPage
import io.github.dobbylee.cherryk.presentation.auth.CurrentUserResolver
import io.github.dobbylee.cherryk.presentation.paging.PageParameters
import io.github.dobbylee.cherryk.presentation.toPositiveLongOrNull
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.security.core.AuthenticatedPrincipal
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/corrections")
class CorrectionHistoryController(
    private val currentUserResolver: CurrentUserResolver,
    private val history: CorrectionHistoryService,
    private val accounts: AccountPresence,
) {
    @GetMapping
    fun list(
        @AuthenticationPrincipal principal: AuthenticatedPrincipal?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<CorrectionHistoryResponse> {
        val userId = userId(principal)
        val page = PageParameters.parseOrNull(cursor, limit) ?: throw CorrectionInvalidRequestException()
        return answer(CorrectionHistoryResponse.from(available { history.findPage(userId, page.after, page.limit) }))
    }

    @GetMapping("/{id}")
    fun detail(
        @AuthenticationPrincipal principal: AuthenticatedPrincipal?,
        @PathVariable id: String,
    ): ResponseEntity<CorrectionDetailResponse> {
        val userId = userId(principal)
        val correctionId = correctionId(id)
        val correction = available { history.find(userId, correctionId) } ?: throw CorrectionNotFoundException()
        return answer(CorrectionDetailResponse.from(correction))
    }

    @DeleteMapping("/{id}")
    fun delete(
        @AuthenticationPrincipal principal: AuthenticatedPrincipal?,
        @PathVariable id: String,
    ): ResponseEntity<Void> {
        val userId = userId(principal)
        val correctionId = correctionId(id)
        val deleted = accounts.whileExists(userId) { available { history.delete(userId, correctionId) } }
        if (!deleted) {
            throw CorrectionNotFoundException()
        }
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build()
    }

    private fun userId(principal: AuthenticatedPrincipal?): Long =
        currentUserResolver.resolve(principal)?.id ?: throw CorrectionAuthenticationException()

    /** An id that cannot exist is answered like one that does not. */
    private fun correctionId(value: String): Long =
        value.toPositiveLongOrNull() ?: throw CorrectionNotFoundException()

    private fun <T> available(read: () -> T): T =
        try {
            read()
        } catch (exception: RuntimeException) {
            throw CorrectionUnavailableException(exception)
        }

    private fun <T : Any> answer(body: T): ResponseEntity<T> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body)
}

data class CorrectionSummaryResponse(
    val correctionId: String,
    val inputType: String,
    val preview: String,
    val mistakeCount: Int,
    val categories: List<String>,
    val createdAt: String,
)

data class CorrectionHistoryResponse(
    val items: List<CorrectionSummaryResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun from(page: CursorPage<CorrectionSummary>) =
            CorrectionHistoryResponse(
                items =
                    page.items.map {
                        CorrectionSummaryResponse(
                            correctionId = it.id.toString(),
                            inputType = it.inputType.databaseValue,
                            preview = it.preview,
                            mistakeCount = it.mistakeCount,
                            categories = it.categories.map(LearningCategory::databaseValue),
                            createdAt = it.createdAt.toString(),
                        )
                    },
                nextCursor = page.nextCursor?.encode(),
            )
    }
}

data class SavedMistakeResponse(
    val category: String,
    val originalPart: String?,
    val correctedPart: String?,
    val explanationEn: String?,
    val severity: String,
) {
    companion object {
        fun from(mistake: SavedMistake) =
            SavedMistakeResponse(
                category = mistake.category.databaseValue,
                originalPart = mistake.originalPart,
                correctedPart = mistake.correctedPart,
                explanationEn = mistake.explanationEn,
                severity = mistake.severity.databaseValue,
            )
    }
}

data class CorrectionDetailResponse(
    val correctionId: String,
    val inputType: String,
    val originalText: String,
    val correctedText: String,
    val explanationEn: String?,
    val mistakes: List<SavedMistakeResponse>,
    val createdAt: String,
) {
    companion object {
        fun from(correction: SavedCorrection) =
            CorrectionDetailResponse(
                correctionId = correction.id.toString(),
                inputType = correction.inputType.databaseValue,
                originalText = correction.originalText,
                correctedText = correction.correctedText,
                explanationEn = correction.explanationEn,
                mistakes = correction.mistakes.map(SavedMistakeResponse::from),
                createdAt = correction.createdAt.toString(),
            )
    }
}

class CorrectionNotFoundException : RuntimeException("Correction was not found.")
