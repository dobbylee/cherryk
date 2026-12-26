package io.github.dobbylee.cherryk.learning.application

import io.github.dobbylee.cherryk.domain.time.currentTimeZoneName
import io.github.dobbylee.cherryk.learning.domain.LearningRhythm
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** The learner's days up to [today], all counted in [timeZone] unless their date was already saved. */
data class LearningCalendar(
    val timeZone: String,
    val today: LocalDate,
    val activeDates: Set<LocalDate>,
)

interface LearningActivityHistory {
    fun supportsTimeZone(timeZone: String): Boolean

    /** Uses the time zone of the account, or [fallbackTimeZone] while it has none. */
    fun calendar(
        userId: Long,
        fallbackTimeZone: String,
        now: Instant,
    ): LearningCalendar
}

class InvalidLearningTimeZone : RuntimeException()

@Service
class LearningRhythmService(
    private val history: LearningActivityHistory,
    private val clock: Clock,
) {
    @Transactional(readOnly = true)
    fun read(
        userId: Long,
        requestedTimeZone: String,
    ): LearningRhythm {
        val timeZone = currentTimeZoneName(requestedTimeZone)
        if (timeZone !in ZoneId.getAvailableZoneIds() || !history.supportsTimeZone(timeZone)) {
            throw InvalidLearningTimeZone()
        }
        val calendar = history.calendar(userId, timeZone, clock.instant())
        return LearningRhythm.calculate(calendar.timeZone, calendar.today, calendar.activeDates)
    }
}
