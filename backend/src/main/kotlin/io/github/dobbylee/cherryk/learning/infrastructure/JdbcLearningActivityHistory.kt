package io.github.dobbylee.cherryk.learning.infrastructure

import io.github.dobbylee.cherryk.learning.api.ActivityDates
import io.github.dobbylee.cherryk.learning.api.LearnerLock
import io.github.dobbylee.cherryk.learning.api.LearnerMissingException
import io.github.dobbylee.cherryk.learning.api.LearningActivityRecorder
import io.github.dobbylee.cherryk.learning.api.LearningActivitySource
import io.github.dobbylee.cherryk.learning.application.LearningActivityHistory
import io.github.dobbylee.cherryk.learning.application.LearningCalendar
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@Repository
class JdbcLearningActivityHistory(
    private val jdbc: JdbcClient,
) : LearnerLock,
    LearningActivityRecorder,
    ActivityDates,
    LearningActivityHistory {
    @Transactional(propagation = Propagation.MANDATORY)
    override fun lock(userId: Long) {
        lockedLearner(userId) ?: throw LearnerMissingException()
    }

    /** The date comes from PostgreSQL alone, so Java's time zone data can never disagree with it. */
    @Transactional(propagation = Propagation.MANDATORY)
    override fun record(
        userId: Long,
        source: LearningActivitySource,
        sourceId: Long,
        occurredAt: Instant,
    ) {
        val column =
            when (source) {
                LearningActivitySource.CORRECTION -> "correction_id"
                LearningActivitySource.QUIZ_ATTEMPT -> "quiz_attempt_id"
            }
        jdbc
            .sql(
                """
                INSERT INTO learning_activities (user_id, $column, occurred_at, local_date, time_zone)
                SELECT id, :sourceId, :occurredAt, (:occurredAt AT TIME ZONE time_zone)::date, time_zone
                FROM users
                WHERE id = :userId
                ON CONFLICT ($column) DO NOTHING
                """.trimIndent(),
            ).param("userId", userId)
            .param("sourceId", sourceId)
            .param("occurredAt", occurredAt.atOffset(ZoneOffset.UTC))
            .update()
    }

    @Transactional(propagation = Propagation.MANDATORY)
    override fun settle(
        userId: Long,
        newTimeZone: String,
    ) {
        val learner = lockedLearner(userId) ?: return
        jdbc
            .sql(
                """
                UPDATE learning_activities
                SET local_date = (occurred_at AT TIME ZONE :timeZone)::date, time_zone = :timeZone
                WHERE user_id = :userId AND local_date IS NULL
                """.trimIndent(),
            ).param("timeZone", learner.timeZone ?: newTimeZone)
            .param("userId", userId)
            .update()
    }

    override fun supportsTimeZone(timeZone: String): Boolean =
        jdbc
            .sql("SELECT EXISTS (SELECT 1 FROM pg_timezone_names WHERE name = :timeZone)")
            .param("timeZone", timeZone)
            .query(Boolean::class.java)
            .single()

    // One statement, so a time zone change in between cannot mix two time zones.
    override fun calendar(
        userId: Long,
        fallbackTimeZone: String,
        now: Instant,
    ): LearningCalendar {
        val rows =
            jdbc
                .sql(
                    """
                    SELECT DISTINCT
                        learner.time_zone,
                        (:now AT TIME ZONE learner.time_zone)::date AS today,
                        COALESCE(
                            activity.local_date,
                            (activity.occurred_at AT TIME ZONE learner.time_zone)::date
                        ) AS active_date
                    FROM (
                        SELECT COALESCE((SELECT time_zone FROM users WHERE id = :userId), :fallback) AS time_zone
                    ) learner
                    LEFT JOIN learning_activities activity
                        ON activity.user_id = :userId AND activity.occurred_at <= :now
                    """.trimIndent(),
                ).param("userId", userId)
                .param("fallback", fallbackTimeZone)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query { row, _ ->
                    Triple(
                        row.getString("time_zone"),
                        row.getObject("today", LocalDate::class.java),
                        row.getObject("active_date", LocalDate::class.java) as LocalDate?,
                    )
                }.list()
        val (timeZone, today) = rows.first()
        return LearningCalendar(timeZone, today, rows.mapNotNullTo(mutableSetOf()) { it.third })
    }

    private class LockedLearner(
        val timeZone: String?,
    )

    private fun lockedLearner(userId: Long): LockedLearner? =
        jdbc
            .sql("SELECT time_zone FROM users WHERE id = :userId FOR NO KEY UPDATE")
            .param("userId", userId)
            .query { row, _ -> LockedLearner(row.getString("time_zone")) }
            .optional()
            .orElse(null)
}
