package io.github.dobbylee.cherryk.learning.application

import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.paging.CreatedAtCursor
import io.github.dobbylee.cherryk.domain.paging.CursorPage
import io.github.dobbylee.cherryk.learning.domain.LearningSkill
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

data class LearnerMistake(
    val id: Long,
    val correctionId: Long,
    val category: LearningCategory,
    val originalPart: String?,
    val correctedPart: String?,
    val explanationEn: String?,
    val severity: MistakeSeverity,
    val createdAt: Instant,
)

data class ActiveDay(
    val date: LocalDate,
    val activityCount: Int,
)

data class ActivityYear(
    val timeZone: String,
    val from: LocalDate,
    val today: LocalDate,
    val activeDays: List<ActiveDay>,
)

/** Calculated from corrections and answers on every read; nothing is stored. */
interface LearningProgressHistory {
    /** Only categories with evidence. */
    fun skills(userId: Long): List<LearningSkill>

    fun mistakes(
        userId: Long,
        category: LearningCategory,
        after: CreatedAtCursor?,
        limit: Int,
    ): List<LearnerMistake>

    /** The last [days] local dates of the learner, today included. */
    fun activity(
        userId: Long,
        days: Int,
        now: Instant,
    ): ActivityYear
}

@Service
@Transactional(readOnly = true)
class LearningProgressService(
    private val history: LearningProgressHistory,
    private val clock: Clock,
) {
    fun skills(userId: Long): List<LearningSkill> {
        val found = history.skills(userId).associateBy(LearningSkill::category)
        return LearningCategory.entries.map { found[it] ?: LearningSkill(it) }
    }

    fun mistakes(
        userId: Long,
        category: LearningCategory,
        after: CreatedAtCursor?,
        limit: Int,
    ): CursorPage<LearnerMistake> =
        CursorPage.of(limit, { CreatedAtCursor(it.createdAt, it.id) }) { history.mistakes(userId, category, after, it) }

    fun activityYear(userId: Long): ActivityYear = history.activity(userId, CALENDAR_DAYS, clock.instant())

    private companion object {
        /** 53 full weeks, so that a year fits whatever weekday today is. */
        const val CALENDAR_DAYS = 371
    }
}
