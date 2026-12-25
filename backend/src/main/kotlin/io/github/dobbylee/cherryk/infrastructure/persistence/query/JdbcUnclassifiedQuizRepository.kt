package io.github.dobbylee.cherryk.infrastructure.persistence.query

import io.github.dobbylee.cherryk.application.quiz.UnclassifiedQuiz
import io.github.dobbylee.cherryk.application.quiz.UnclassifiedQuizCursor
import io.github.dobbylee.cherryk.application.quiz.UnclassifiedQuizRepository
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.categoryOf
import io.github.dobbylee.cherryk.domain.quiz.QuizChoiceContent
import io.github.dobbylee.cherryk.domain.quiz.QuizType
import io.github.dobbylee.cherryk.domain.user.UserLevel
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.time.ZoneOffset

@Repository
class JdbcUnclassifiedQuizRepository(
    private val jdbcClient: JdbcClient,
) : UnclassifiedQuizRepository {
    override fun findApprovedWithoutDetailTag(
        after: UnclassifiedQuizCursor?,
        limit: Int,
    ): List<UnclassifiedQuiz> {
        val afterFilter =
            if (after == null) {
                ""
            } else {
                "AND (created_at, id) > (:afterCreatedAt, :afterId)"
            }
        val query =
            jdbcClient
                .sql(
                    """
                    SELECT
                        id, quiz_type, tag, category_code, error_pattern, difficulty,
                        question_en, sentence_ko, answer_explanation_en, created_at
                    FROM quiz_questions
                    WHERE status = 'approved'
                      AND detail_tag IS NULL
                      $afterFilter
                    ORDER BY created_at, id
                    LIMIT :limit
                    """.trimIndent(),
                ).param("limit", limit)
        val quizzes =
            if (after == null) {
                query
            } else {
                query
                    .param("afterCreatedAt", after.createdAt.atOffset(ZoneOffset.UTC))
                    .param("afterId", after.id)
            }.query { resultSet, _ -> resultSet.toQuizWithoutChoices() }
                .list()
        if (quizzes.isEmpty()) {
            return emptyList()
        }

        val choices = findChoices(quizzes.map(UnclassifiedQuiz::id))
        return quizzes.map { quiz -> quiz.copy(choices = choices[quiz.id].orEmpty()) }
    }

    private fun findChoices(quizIds: List<Long>): Map<Long, List<QuizChoiceContent>> =
        jdbcClient
            .sql(
                """
                SELECT quiz_question_id, choice_text, is_correct, sort_order
                FROM quiz_choices
                WHERE quiz_question_id IN (:quizIds)
                ORDER BY quiz_question_id, sort_order
                """.trimIndent(),
            ).param("quizIds", quizIds)
            .query { resultSet, _ ->
                resultSet.getLong("quiz_question_id") to
                    QuizChoiceContent(
                        text = resultSet.getString("choice_text"),
                        correct = resultSet.getBoolean("is_correct"),
                        sortOrder = resultSet.getInt("sort_order"),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })
}

private fun ResultSet.toQuizWithoutChoices(): UnclassifiedQuiz {
    val tag = GrammarTag.fromDatabase(getString("tag"))
    return UnclassifiedQuiz(
        id = getLong("id"),
        quizType = QuizType.fromDatabase(getString("quiz_type")),
        tag = tag,
        category = getString("category_code")?.let(LearningCategory::fromDatabase) ?: categoryOf(null, tag),
        errorPattern = getString("error_pattern")?.let(ErrorPattern::fromDatabase),
        difficulty = UserLevel.fromDatabase(getString("difficulty")),
        questionEn = getString("question_en"),
        sentenceKo = getString("sentence_ko"),
        choices = emptyList(),
        answerExplanationEn = getString("answer_explanation_en"),
        createdAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
    )
}
