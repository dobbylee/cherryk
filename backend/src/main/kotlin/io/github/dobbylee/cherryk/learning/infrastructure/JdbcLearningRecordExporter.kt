package io.github.dobbylee.cherryk.learning.infrastructure

import io.github.dobbylee.cherryk.application.account.AccountDataExporter
import io.github.dobbylee.cherryk.application.account.ExportedLearningActivity
import io.github.dobbylee.cherryk.application.account.ExportedTagStat
import io.github.dobbylee.cherryk.infrastructure.persistence.account.fewRowsOf
import io.github.dobbylee.cherryk.infrastructure.persistence.account.instant
import io.github.dobbylee.cherryk.infrastructure.persistence.account.pagesOf
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.time.LocalDate

@Repository
class JdbcLearningRecordExporter(
    private val jdbcClient: JdbcClient,
) : AccountDataExporter {
    override fun sections(userId: Long): Map<String, Sequence<Any>> =
        mapOf(
            "tagStats" to
                jdbcClient.fewRowsOf(
                    "SELECT tag, count, last_seen_at FROM user_tag_stats WHERE user_id = :userId ORDER BY tag",
                    userId,
                ) { ExportedTagStat(it.getString("tag"), it.getInt("count"), it.instant("last_seen_at")) },
            "learningActivities" to
                jdbcClient
                    .pagesOf(
                        """
                        SELECT id, correction_id, quiz_attempt_id, occurred_at, local_date, time_zone
                        FROM learning_activities
                        WHERE user_id = :userId
                        """.trimIndent(),
                        userId,
                    ) {
                        ExportedLearningActivity(
                            correctionId = it.getString("correction_id"),
                            quizAttemptId = it.getString("quiz_attempt_id"),
                            occurredAt = it.instant("occurred_at"),
                            localDate = it.getObject("local_date", LocalDate::class.java),
                            timeZone = it.getString("time_zone"),
                        )
                    }.flatten(),
        )
}
