package io.github.dobbylee.cherryk.learning.presentation

import io.github.dobbylee.cherryk.learning.application.ActivityCalendar
import io.github.dobbylee.cherryk.learning.application.LearningProgressService
import io.github.dobbylee.cherryk.learning.domain.LearningSkill
import io.github.dobbylee.cherryk.presentation.auth.CurrentUserResolver
import org.springframework.http.CacheControl
import org.springframework.http.ResponseEntity
import org.springframework.security.core.AuthenticatedPrincipal
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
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

    @GetMapping("/calendar")
    fun calendar(
        @AuthenticationPrincipal principal: AuthenticatedPrincipal?,
    ): ResponseEntity<LearningCalendarResponse> =
        answer(LearningCalendarResponse.from(service.activityCalendar(userId(principal))))

    private fun userId(principal: AuthenticatedPrincipal?): Long =
        currentUserResolver.resolve(principal)?.id ?: throw LearningAuthenticationRequired()

    private fun <T : Any> answer(body: T): ResponseEntity<T> =
        ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body)
}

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
        fun from(calendar: ActivityCalendar) =
            LearningCalendarResponse(
                timeZone = calendar.timeZone,
                from = calendar.from.toString(),
                today = calendar.today.toString(),
                days = calendar.activeDays.map { ActiveDayResponse(it.date.toString(), it.activityCount) },
            )
    }
}
