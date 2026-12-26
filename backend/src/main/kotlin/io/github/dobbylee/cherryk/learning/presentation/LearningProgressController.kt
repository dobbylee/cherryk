package io.github.dobbylee.cherryk.learning.presentation

import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.paging.CursorPage
import io.github.dobbylee.cherryk.learning.application.ActivityYear
import io.github.dobbylee.cherryk.learning.application.LearnerMistake
import io.github.dobbylee.cherryk.learning.application.LearningProgressService
import io.github.dobbylee.cherryk.learning.domain.LearningSkill
import io.github.dobbylee.cherryk.presentation.auth.CurrentUserResolver
import io.github.dobbylee.cherryk.presentation.paging.PageParameters
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.security.core.AuthenticatedPrincipal
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/learning")
class LearningProgressController(
    private val currentUserResolver: CurrentUserResolver,
    private val service: LearningProgressService,
) {
    @GetMapping("/skills")
    fun skills(
        @AuthenticationPrincipal principal: AuthenticatedPrincipal?,
    ): ResponseEntity<LearningSkillsResponse> =
        answer(LearningSkillsResponse.from(service.skills(userId(principal))))

    @GetMapping("/mistakes")
    fun mistakes(
        @AuthenticationPrincipal principal: AuthenticatedPrincipal?,
        @RequestParam(required = false) category: String?,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: String?,
    ): ResponseEntity<LearningMistakesResponse> {
        val userId = userId(principal)
        val requested = LearningCategory.entries.firstOrNull { it.databaseValue == category }
        val page = PageParameters.parseOrNull(cursor, limit)
        if (requested == null || page == null) {
            throw InvalidLearningProgressRequest()
        }
        return answer(LearningMistakesResponse.from(service.mistakes(userId, requested, page.after, page.limit)))
    }

    @GetMapping("/calendar")
    fun calendar(
        @AuthenticationPrincipal principal: AuthenticatedPrincipal?,
    ): ResponseEntity<LearningCalendarResponse> =
        answer(LearningCalendarResponse.from(service.activityYear(userId(principal))))

    private fun userId(principal: AuthenticatedPrincipal?): Long =
        currentUserResolver.resolve(principal)?.id ?: throw LearningAuthenticationRequired()

    private fun <T : Any> answer(body: T): ResponseEntity<T> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body)
}

class InvalidLearningProgressRequest : RuntimeException()

data class LearningSkillResponse(
    val category: String,
    val state: String,
    val evidenceCount: Int,
    val correctCount: Int,
    val writingCount: Int,
    val lastEvidenceAt: String?,
)

data class LearningSkillsResponse(
    val skills: List<LearningSkillResponse>,
) {
    companion object {
        fun from(skills: List<LearningSkill>) =
            LearningSkillsResponse(
                skills.map {
                    LearningSkillResponse(
                        category = it.category.databaseValue,
                        state = it.state.value,
                        evidenceCount = it.evidenceCount,
                        correctCount = it.correctCount,
                        writingCount = it.writingCount,
                        lastEvidenceAt = it.lastEvidenceAt?.toString(),
                    )
                },
            )
    }
}

data class LearningMistakeResponse(
    val mistakeId: String,
    val correctionId: String,
    val category: String,
    val originalPart: String?,
    val correctedPart: String?,
    val explanationEn: String?,
    val severity: String,
    val createdAt: String,
)

data class LearningMistakesResponse(
    val items: List<LearningMistakeResponse>,
    val nextCursor: String?,
) {
    companion object {
        fun from(page: CursorPage<LearnerMistake>) =
            LearningMistakesResponse(
                items =
                    page.items.map {
                        LearningMistakeResponse(
                            mistakeId = it.id.toString(),
                            correctionId = it.correctionId.toString(),
                            category = it.category.databaseValue,
                            originalPart = it.originalPart,
                            correctedPart = it.correctedPart,
                            explanationEn = it.explanationEn,
                            severity = it.severity.databaseValue,
                            createdAt = it.createdAt.toString(),
                        )
                    },
                nextCursor = page.nextCursor?.encode(),
            )
    }
}

data class ActiveDayResponse(
    val date: String,
    val count: Int,
)

data class LearningCalendarResponse(
    val timeZone: String,
    val from: String,
    val today: String,
    val days: List<ActiveDayResponse>,
) {
    companion object {
        fun from(year: ActivityYear) =
            LearningCalendarResponse(
                timeZone = year.timeZone,
                from = year.from.toString(),
                today = year.today.toString(),
                days = year.activeDays.map { ActiveDayResponse(it.date.toString(), it.activityCount) },
            )
    }
}
