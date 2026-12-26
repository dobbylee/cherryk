package io.github.dobbylee.cherryk.learning.infrastructure

import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.storedCategorySql
import io.github.dobbylee.cherryk.learning.application.ActiveDay
import io.github.dobbylee.cherryk.learning.application.ActivityCalendar
import io.github.dobbylee.cherryk.learning.application.LearningProgressHistory
import io.github.dobbylee.cherryk.learning.domain.LearningSkill
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
class JdbcLearningProgressHistory(
    private val jdbc: JdbcClient,
) : LearningProgressHistory {
    override fun skills(userId: Long): List<LearningSkill> =
        jdbc
            .sql(
                """
                WITH latest_attempt AS (
                    SELECT DISTINCT ON (quiz_question_id) quiz_question_id, is_correct, created_at, id
                    FROM quiz_attempts
                    WHERE user_id = :userId
                    ORDER BY quiz_question_id, created_at DESC, id DESC
                ), evidence AS (
                    SELECT ${storedCategorySql("quiz")} AS category,
                           attempt.is_correct AS correct, attempt.created_at AS happened_at, 0 AS kind, attempt.id
                    FROM latest_attempt attempt
                    JOIN quiz_questions quiz ON quiz.id = attempt.quiz_question_id
                    UNION ALL
                    SELECT DISTINCT ${storedCategorySql("mistake")}, false, correction.created_at, 1, correction.id
                    FROM corrections correction
                    JOIN correction_mistakes mistake ON mistake.correction_id = correction.id
                    WHERE correction.user_id = :userId
                ), ranked AS (
                    SELECT *, row_number() OVER (PARTITION BY category ORDER BY happened_at DESC, kind, id DESC) AS position
                    FROM evidence
                )
                SELECT category,
                       count(*) FILTER (WHERE position <= :maxEvidence) AS evidence_count,
                       count(*) FILTER (WHERE position <= :maxEvidence AND correct) AS correct_count,
                       count(*) FILTER (WHERE kind = 1) AS writing_count,
                       max(happened_at) AS last_evidence_at
                FROM ranked
                GROUP BY category
                """.trimIndent(),
            ).param("userId", userId)
            .param("maxEvidence", LearningSkill.MAX_EVIDENCE)
            .query { row, _ ->
                LearningSkill(
                    category = LearningCategory.fromDatabase(row.getString("category")),
                    evidenceCount = row.getInt("evidence_count"),
                    correctCount = row.getInt("correct_count"),
                    writingCount = row.getInt("writing_count"),
                    lastEvidenceAt = row.getObject("last_evidence_at", OffsetDateTime::class.java).toInstant(),
                )
            }.list()

    // One statement, like the rhythm: a time zone change in between cannot mix two of them.
    // Dates after today exist after a move to the west; they show once they have come.
    override fun activity(
        userId: Long,
        now: Instant,
    ): ActivityCalendar {
        val rows =
            jdbc
                .sql(
                    """
                    WITH learner AS (
                        SELECT zone.time_zone, (:now AT TIME ZONE zone.time_zone)::date AS today
                        FROM (
                            SELECT COALESCE((SELECT time_zone FROM users WHERE id = :userId), 'UTC') AS time_zone
                        ) zone
                    ), active AS (
                        SELECT COALESCE(
                                   activity.local_date,
                                   (activity.occurred_at AT TIME ZONE learner.time_zone)::date
                               ) AS active_date
                        FROM learning_activities activity CROSS JOIN learner
                        WHERE activity.user_id = :userId AND activity.occurred_at <= :now
                    )
                    SELECT learner.time_zone, learner.today, active.active_date, count(active.active_date) AS activities
                    FROM learner
                    LEFT JOIN active ON active.active_date <= learner.today
                    GROUP BY learner.time_zone, learner.today, active.active_date
                    ORDER BY active.active_date
                    """.trimIndent(),
                ).param("userId", userId)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .query { row, _ ->
                    Row(
                        timeZone = row.getString("time_zone"),
                        today = row.getObject("today", LocalDate::class.java),
                        activeDate = row.getObject("active_date", LocalDate::class.java),
                        activityCount = row.getInt("activities"),
                    )
                }.list()
        val today = rows.first().today
        val activeDays = rows.mapNotNull { row -> row.activeDate?.let { ActiveDay(it, row.activityCount) } }
        return ActivityCalendar(
            timeZone = rows.first().timeZone,
            from = activeDays.firstOrNull()?.date ?: today,
            today = today,
            activeDays = activeDays,
        )
    }

    private class Row(
        val timeZone: String,
        val today: LocalDate,
        val activeDate: LocalDate?,
        val activityCount: Int,
    )
}
