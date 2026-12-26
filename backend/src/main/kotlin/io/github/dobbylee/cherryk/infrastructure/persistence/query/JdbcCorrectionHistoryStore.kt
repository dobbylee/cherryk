package io.github.dobbylee.cherryk.infrastructure.persistence.query

import io.github.dobbylee.cherryk.application.correction.CorrectionHistoryStore
import io.github.dobbylee.cherryk.application.correction.CorrectionSummary
import io.github.dobbylee.cherryk.application.correction.SavedCorrection
import io.github.dobbylee.cherryk.application.correction.SavedMistake
import io.github.dobbylee.cherryk.domain.correction.CorrectionInputType
import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.storedCategorySql
import io.github.dobbylee.cherryk.domain.paging.CreatedAtCursor
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
class JdbcCorrectionHistoryStore(
    private val jdbcClient: JdbcClient,
) : CorrectionHistoryStore {
    override fun findPage(
        userId: Long,
        after: CreatedAtCursor?,
        limit: Int,
    ): List<CorrectionSummary> =
        jdbcClient
            .sql(
                """
                SELECT correction.id, correction.input_type, correction.created_at,
                       CASE
                           WHEN char_length(correction.original_text) > $PREVIEW_LENGTH
                           THEN left(correction.original_text, $PREVIEW_LENGTH) || '…'
                           ELSE correction.original_text
                       END AS preview,
                       found.mistake_count, found.categories
                FROM corrections correction
                CROSS JOIN LATERAL (
                    SELECT count(*) AS mistake_count,
                           string_agg(DISTINCT ${storedCategorySql("mistake")}, ',') AS categories
                    FROM correction_mistakes mistake
                    WHERE mistake.correction_id = correction.id
                ) found
                WHERE correction.user_id = :userId
                  ${if (after == null) "" else "AND (correction.created_at, correction.id) < (:afterCreatedAt, :afterId)"}
                ORDER BY correction.created_at DESC, correction.id DESC
                LIMIT :limit
                """.trimIndent(),
            ).param("userId", userId)
            .param("limit", limit)
            .let { query ->
                if (after == null) {
                    query
                } else {
                    query.param("afterCreatedAt", after.createdAt.atOffset(ZoneOffset.UTC)).param("afterId", after.id)
                }
            }.query { row, _ ->
                CorrectionSummary(
                    id = row.getLong("id"),
                    inputType = CorrectionInputType.fromDatabase(row.getString("input_type")),
                    preview = row.getString("preview"),
                    mistakeCount = row.getInt("mistake_count"),
                    categories =
                        row
                            .getString("categories")
                            ?.split(",")
                            ?.map(LearningCategory::fromDatabase)
                            ?.sorted()
                            .orEmpty(),
                    createdAt = row.getInstant("created_at"),
                )
            }.list()

    override fun find(
        userId: Long,
        correctionId: Long,
    ): SavedCorrection? =
        jdbcClient
            .sql(
                """
                SELECT id, input_type, original_text, corrected_text, explanation_en, created_at
                FROM corrections
                WHERE id = :correctionId AND user_id = :userId
                """.trimIndent(),
            ).param("correctionId", correctionId)
            .param("userId", userId)
            .query { row, _ ->
                SavedCorrection(
                    id = row.getLong("id"),
                    inputType = CorrectionInputType.fromDatabase(row.getString("input_type")),
                    originalText = row.getString("original_text"),
                    correctedText = row.getString("corrected_text"),
                    explanationEn = row.getString("explanation_en"),
                    mistakes = emptyList(),
                    createdAt = row.getInstant("created_at"),
                )
            }.optional()
            .orElse(null)
            ?.let { it.copy(mistakes = findMistakes(it.id)) }

    override fun findTags(
        userId: Long,
        correctionId: Long,
    ): List<GrammarTag> =
        jdbcClient
            .sql(
                """
                SELECT DISTINCT mistake.tag
                FROM correction_mistakes mistake
                JOIN corrections correction ON correction.id = mistake.correction_id
                WHERE correction.id = :correctionId AND correction.user_id = :userId
                """.trimIndent(),
            ).param("correctionId", correctionId)
            .param("userId", userId)
            .query { row, _ -> GrammarTag.fromDatabase(row.getString("tag")) }
            .list()

    override fun delete(
        userId: Long,
        correctionId: Long,
    ): Boolean =
        jdbcClient
            .sql("DELETE FROM corrections WHERE id = :correctionId AND user_id = :userId")
            .param("correctionId", correctionId)
            .param("userId", userId)
            .update() == 1

    private fun findMistakes(correctionId: Long): List<SavedMistake> =
        jdbcClient
            .sql(
                """
                SELECT ${storedCategorySql("mistake")} AS category,
                       mistake.original_part, mistake.corrected_part, mistake.explanation_en, mistake.severity
                FROM correction_mistakes mistake
                WHERE mistake.correction_id = :correctionId
                ORDER BY mistake.id
                """.trimIndent(),
            ).param("correctionId", correctionId)
            .query { row, _ ->
                SavedMistake(
                    category = LearningCategory.fromDatabase(row.getString("category")),
                    originalPart = row.getString("original_part"),
                    correctedPart = row.getString("corrected_part"),
                    explanationEn = row.getString("explanation_en"),
                    severity = MistakeSeverity.fromDatabase(row.getString("severity")),
                )
            }.list()

    private companion object {
        const val PREVIEW_LENGTH = 120
    }
}

private fun ResultSet.getInstant(column: String): Instant = getObject(column, OffsetDateTime::class.java).toInstant()
