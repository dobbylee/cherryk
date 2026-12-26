package io.github.dobbylee.cherryk.learning.application

import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.learning.domain.LearningSkill
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate

data class ActiveDay(
    val date: LocalDate,
    val activityCount: Int,
)

data class ActivityCalendar(
    val timeZone: String,
    /** The first active day, or today without any. */
    val from: LocalDate,
    val today: LocalDate,
    val activeDays: List<ActiveDay>,
)

/** Calculated from corrections and answers on every read; nothing is stored. */
interface LearningProgressHistory {
    /** Only categories with evidence. */
    fun skills(userId: Long): List<LearningSkill>

    /** All active local dates of the learner until today. */
    fun activity(
        userId: Long,
        now: Instant,
    ): ActivityCalendar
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

    fun activityCalendar(userId: Long): ActivityCalendar = history.activity(userId, clock.instant())
}
