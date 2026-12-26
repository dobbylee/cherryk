package io.github.dobbylee.cherryk.learning.infrastructure

import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.storedCategorySql
import io.github.dobbylee.cherryk.domain.paging.CreatedAtCursor
import io.github.dobbylee.cherryk.learning.application.ActiveDay
import io.github.dobbylee.cherryk.learning.application.ActivityYear
import io.github.dobbylee.cherryk.learning.application.LearnerMistake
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

    override fun mistakes(
        userId: Long,
        category: LearningCategory,
        after: CreatedAtCursor?,
        limit: Int,
    ): List<LearnerMistake> =
        jdbc
            .sql(
                """
                SELECT mistake.id, correction.id AS correction_id, mistake.original_part, mistake.corrected_part,
                       mistake.explanation_en, mistake.severity, correction.created_at
                FROM corrections correction
                JOIN correction_mistakes mistake ON mistake.correction_id = correction.id
                WHERE correction.user_id = :userId
                  AND ${storedCategorySql("mistake")} = :category
                  ${if (after == null) "" else "AND (correction.created_at, mistake.id) < (:afterCreatedAt, :afterId)"}
                ORDER BY correction.created_at DESC, mistake.id DESC
                LIMIT :limit
                """.trimIndent(),
            ).param("userId", userId)
            .param("category", category.databaseValue)
            .param("limit", limit)
            .let { query ->
                if (after == null) {
                    query
                } else {
                    query.param("afterCreatedAt", after.createdAt.atOffset(ZoneOffset.UTC)).param("afterId", after.id)
                }
            }.query { row, _ ->
                LearnerMistake(
                    id = row.getLong("id"),
                    correctionId = row.getLong("correction_id"),
                    category = category,
                    originalPart = row.getString("original_part"),
                    correctedPart = row.getString("corrected_part"),
                    explanationEn = row.getString("explanation_en"),
                    severity = MistakeSeverity.fromDatabase(row.getString("severity")),
                    createdAt = row.getObject("created_at", OffsetDateTime::class.java).toInstant(),
                )
            }.list()

    // One statement, like the rhythm: a time zone change in between cannot mix two of them.
    // Dates after today exist after a move to the west; they show once they have come.
    override fun activity(
        userId: Long,
        days: Int,
        now: Instant,
    ): ActivityYear {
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
                    LEFT JOIN active
                        ON active.active_date > learner.today - CAST(:days AS integer)
                        AND active.active_date <= learner.today
                    GROUP BY learner.time_zone, learner.today, active.active_date
                    ORDER BY active.active_date
                    """.trimIndent(),
                ).param("userId", userId)
                .param("now", now.atOffset(ZoneOffset.UTC))
                .param("days", days)
                .query { row, _ ->
                    Row(
                        timeZone = row.getString("time_zone"),
                        today = row.getObject("today", LocalDate::class.java),
                        activeDate = row.getObject("active_date", LocalDate::class.java),
                        activityCount = row.getInt("activities"),
                    )
                }.list()
        val today = rows.first().today
        return ActivityYear(
            timeZone = rows.first().timeZone,
            from = today.minusDays(days - 1L),
            today = today,
            activeDays = rows.mapNotNull { row -> row.activeDate?.let { ActiveDay(it, row.activityCount) } },
        )
    }

    private class Row(
        val timeZone: String,
        val today: LocalDate,
        val activeDate: LocalDate?,
        val activityCount: Int,
    )
}
