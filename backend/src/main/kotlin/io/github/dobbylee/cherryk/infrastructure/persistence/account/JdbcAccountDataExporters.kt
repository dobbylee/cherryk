package io.github.dobbylee.cherryk.infrastructure.persistence.account

import io.github.dobbylee.cherryk.application.account.AccountDataExporter
import io.github.dobbylee.cherryk.application.account.ExportedAccount
import io.github.dobbylee.cherryk.application.account.ExportedAccountReader
import io.github.dobbylee.cherryk.application.account.ExportedCorrection
import io.github.dobbylee.cherryk.application.account.ExportedDailyUsage
import io.github.dobbylee.cherryk.application.account.ExportedDevice
import io.github.dobbylee.cherryk.application.account.ExportedIdentity
import io.github.dobbylee.cherryk.application.account.ExportedMistake
import io.github.dobbylee.cherryk.application.account.ExportedQuizAttempt
import io.github.dobbylee.cherryk.application.account.ExportedRole
import io.github.dobbylee.cherryk.application.account.ExportedSecurityEvent
import io.github.dobbylee.cherryk.application.account.ExportedUsageRequest
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.categoryOf
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.LocalDate

@Repository
class JdbcAccountRecordExporter(
    private val jdbcClient: JdbcClient,
) : ExportedAccountReader,
    AccountDataExporter {
    override fun find(userId: Long): ExportedAccount? =
        jdbcClient
            .sql(
                """
                SELECT id, display_name, email, email_verified, image, level, explanation_language,
                       time_zone, age_confirmed_at, created_at, updated_at, last_seen_at
                FROM users
                WHERE id = :userId
                """.trimIndent(),
            ).param("userId", userId)
            .query { row, _ ->
                ExportedAccount(
                    id = row.getString("id"),
                    displayName = row.getString("display_name"),
                    email = row.getString("email"),
                    emailVerified = row.getBoolean("email_verified"),
                    image = row.getString("image"),
                    level = row.getString("level"),
                    explanationLanguage = row.getString("explanation_language"),
                    timeZone = row.getString("time_zone"),
                    ageConfirmedAt = row.instantOrNull("age_confirmed_at"),
                    createdAt = row.instant("created_at"),
                    updatedAt = row.instant("updated_at"),
                    lastActiveAt = row.instantOrNull("last_seen_at"),
                )
            }.optional()
            .orElse(null)

    override fun sections(userId: Long): Map<String, Sequence<Any>> =
        mapOf(
            "identities" to
                jdbcClient.fewRowsOf(
                    "SELECT issuer, subject, created_at FROM user_identities WHERE user_id = :userId ORDER BY id",
                    userId,
                ) { ExportedIdentity(it.getString("issuer"), it.getString("subject"), it.instant("created_at")) },
            "roles" to
                jdbcClient.fewRowsOf(
                    "SELECT role, granted_at, revoked_at FROM user_roles WHERE user_id = :userId ORDER BY role",
                    userId,
                ) { ExportedRole(it.getString("role"), it.instant("granted_at"), it.instantOrNull("revoked_at")) },
            "devices" to
                jdbcClient
                    .pagesOf(
                        """
                        SELECT id, device_name, login_method, created_at, last_used_at, expires_at
                        FROM auth_sessions
                        WHERE user_id = :userId
                        """.trimIndent(),
                        userId,
                    ) {
                        ExportedDevice(
                            id = it.getString("id"),
                            deviceName = it.getString("device_name"),
                            loginMethod = it.getString("login_method"),
                            createdAt = it.instant("created_at"),
                            lastUsedAt = it.instant("last_used_at"),
                            expiresAt = it.instant("expires_at"),
                        )
                    }.flatten(),
            "securityEvents" to
                jdbcClient
                    .pagesOf(
                        "SELECT id, event_type, session_id, occurred_at FROM auth_events WHERE user_id = :userId",
                        userId,
                    ) {
                        ExportedSecurityEvent(
                            type = it.getString("event_type"),
                            deviceId = it.getString("session_id"),
                            occurredAt = it.instant("occurred_at"),
                        )
                    }.flatten(),
        )
}

@Repository
class JdbcCorrectionExporter(
    private val jdbcClient: JdbcClient,
) : AccountDataExporter {
    override fun sections(userId: Long): Map<String, Sequence<Any>> =
        mapOf(
            "corrections" to
                jdbcClient
                    .pagesOf(
                        """
                        SELECT id, input_type, original_text, corrected_text, natural_text, explanation_en, created_at
                        FROM corrections
                        WHERE user_id = :userId
                        """.trimIndent(),
                        userId,
                    ) {
                        it.getLong("id") to
                            ExportedCorrection(
                                id = it.getString("id"),
                                inputType = it.getString("input_type"),
                                originalText = it.getString("original_text"),
                                correctedText = it.getString("corrected_text"),
                                naturalText = it.getString("natural_text"),
                                explanationEn = it.getString("explanation_en"),
                                createdAt = it.instant("created_at"),
                                mistakes = emptyList(),
                            )
                    }.flatMap { page ->
                        val mistakes = mistakesOf(page.map { (id) -> id })
                        page.map { (id, correction) -> correction.copy(mistakes = mistakes[id].orEmpty()) }
                    },
        )

    private fun mistakesOf(correctionIds: List<Long>): Map<Long, List<ExportedMistake>> =
        jdbcClient
            .sql(
                """
                SELECT correction_id, tag, category_code, original_part, corrected_part, explanation_en, severity
                FROM correction_mistakes
                WHERE correction_id IN (:correctionIds)
                ORDER BY id
                """.trimIndent(),
            ).param("correctionIds", correctionIds)
            .query { row, _ ->
                row.getLong("correction_id") to
                    ExportedMistake(
                        tag = row.getString("tag"),
                        category = row.category(),
                        originalPart = row.getString("original_part"),
                        correctedPart = row.getString("corrected_part"),
                        explanationEn = row.getString("explanation_en"),
                        severity = row.getString("severity"),
                    )
            }.list()
            .groupBy({ (correctionId) -> correctionId }, { (_, mistake) -> mistake })
}

@Repository
class JdbcQuizAttemptExporter(
    private val jdbcClient: JdbcClient,
) : AccountDataExporter {
    /** Joins only the selected choice. The explanation of the answer is left out because it may name the right one. */
    override fun sections(userId: Long): Map<String, Sequence<Any>> =
        mapOf(
            "quizAttempts" to
                jdbcClient
                    .pagesOf(
                        """
                        SELECT attempt.id, attempt.quiz_question_id, attempt.is_correct, attempt.created_at,
                               quiz.quiz_type, quiz.tag, quiz.category_code, quiz.difficulty,
                               quiz.question_en, quiz.sentence_ko, selected.choice_text
                        FROM quiz_attempts attempt
                        JOIN quiz_questions quiz ON quiz.id = attempt.quiz_question_id
                        JOIN quiz_choices selected ON selected.id = attempt.selected_choice_id
                        WHERE attempt.user_id = :userId
                        """.trimIndent(),
                        userId,
                    ) {
                        ExportedQuizAttempt(
                            id = it.getString("id"),
                            quizId = it.getString("quiz_question_id"),
                            quizType = it.getString("quiz_type"),
                            tag = it.getString("tag"),
                            category = it.category(),
                            difficulty = it.getString("difficulty"),
                            questionEn = it.getString("question_en"),
                            sentenceKo = it.getString("sentence_ko"),
                            selectedChoice = it.getString("choice_text"),
                            isCorrect = it.getBoolean("is_correct"),
                            attemptedAt = it.instant("created_at"),
                        )
                    }.flatten(),
        )
}

@Repository
class JdbcUsageExporter(
    private val jdbcClient: JdbcClient,
) : AccountDataExporter {
    override fun sections(userId: Long): Map<String, Sequence<Any>> =
        mapOf(
            // At most one row per feature and day.
            "dailyUsage" to
                jdbcClient.fewRowsOf(
                    """
                    SELECT usage_date, feature, units, updated_at
                    FROM usage_counters
                    WHERE user_id = :userId
                    ORDER BY usage_date, feature
                    """.trimIndent(),
                    userId,
                ) {
                    ExportedDailyUsage(
                        date = it.getObject("usage_date", LocalDate::class.java),
                        feature = it.getString("feature"),
                        units = it.getLong("units"),
                        updatedAt = it.instant("updated_at"),
                    )
                },
            "usageRequests" to
                jdbcClient
                    .pagesOf(
                        """
                        SELECT id, usage_date, feature, units, status, created_at, updated_at
                        FROM usage_reservations
                        WHERE user_id = :userId
                        """.trimIndent(),
                        userId,
                    ) {
                        ExportedUsageRequest(
                            date = it.getObject("usage_date", LocalDate::class.java),
                            feature = it.getString("feature"),
                            units = it.getLong("units"),
                            status = it.getString("status"),
                            createdAt = it.instant("created_at"),
                            updatedAt = it.instant("updated_at"),
                        )
                    }.flatten(),
        )
}

/** Rows written by an image that predates classification have no stored category. */
private fun ResultSet.category(): String =
    getString("category_code") ?: categoryOf(null, GrammarTag.fromDatabase(getString("tag"))).databaseValue
