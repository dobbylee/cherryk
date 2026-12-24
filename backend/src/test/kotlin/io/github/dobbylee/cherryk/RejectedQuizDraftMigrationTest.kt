package io.github.dobbylee.cherryk

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RejectedQuizDraftMigrationTest {
    @Test
    fun `V11 applies to an empty database and enforces rejection state`() {
        val postgres = PostgreSQLContainer(TEST_POSTGRES_IMAGE)
        postgres.start()
        try {
            // Later migrations must not change what this test observes.
            migrate(postgres, "11")
            migrate(postgres, "11")

            postgres.createConnection("").use { connection ->
                assertEquals("11", latestVersion(connection))
                insertQuiz(connection, 3101, "empty-approved", "approved")
                assertRejectionConstraints(connection, approvedId = 3101, approvedFingerprint = "empty-approved")
            }
        } finally {
            postgres.stop()
        }
    }

    @Test
    fun `V11 preserves existing quiz lifecycle data`() {
        val postgres = PostgreSQLContainer(TEST_POSTGRES_IMAGE)
        postgres.start()
        try {
            migrate(postgres, "10")
            postgres.createConnection("").use { connection ->
                insertQuiz(connection, 3001, "existing-draft", "draft")
                insertQuiz(connection, 3002, "existing-approved", "approved")
                insertQuiz(connection, 3003, "existing-retired", "retired")
                assertFailsWith<SQLException> {
                    insertQuiz(connection, 3004, "existing-rejected", "rejected")
                }
            }
            val before = postgres.createConnection("").use(::quizSnapshot)

            migrate(postgres, "11")

            postgres.createConnection("").use { connection ->
                assertEquals("11", latestVersion(connection))
                assertEquals(before, quizSnapshot(connection))
                assertEquals(
                    3,
                    queryInt(
                        connection,
                        """
                        SELECT count(*)
                        FROM quiz_questions
                        WHERE rejected_at IS NULL
                          AND rejection_reason IS NULL
                        """.trimIndent(),
                    ),
                )
                assertEquals(12, queryInt(connection, "SELECT count(*) FROM quiz_choices"))
                assertRejectionConstraints(connection, approvedId = 3002, approvedFingerprint = "existing-approved")
            }
        } finally {
            postgres.stop()
        }
    }

    private fun assertRejectionConstraints(
        connection: Connection,
        approvedId: Long,
        approvedFingerprint: String,
    ) {
        connection.createStatement().use { statement ->
            assertFailsWith<SQLException> {
                statement.execute(
                    "UPDATE quiz_questions SET status = 'rejected' WHERE id = $approvedId",
                )
            }
            assertFailsWith<SQLException> {
                statement.execute(
                    "UPDATE quiz_questions SET rejected_at = now() WHERE id = $approvedId",
                )
            }
            assertFailsWith<SQLException> {
                statement.execute(
                    "UPDATE quiz_questions SET rejection_reason = 'other' WHERE id = $approvedId",
                )
            }
        }
        assertFailsWith<SQLException> {
            insertQuiz(
                connection,
                9001,
                "invalid-reason",
                "rejected",
                rejectionColumns = ", rejected_at, rejection_reason",
                rejectionValues = ", now(), 'free text'",
            )
        }

        insertQuiz(
            connection,
            9002,
            approvedFingerprint,
            "rejected",
            rejectionColumns = ", rejected_at",
            rejectionValues = ", now()",
        )
        insertQuiz(
            connection,
            9003,
            approvedFingerprint,
            "rejected",
            rejectionColumns = ", rejected_at, rejection_reason, supersedes_quiz_id",
            rejectionValues = ", now(), 'level_mismatch', $approvedId",
        )
        insertQuiz(
            connection,
            9004,
            approvedFingerprint,
            "rejected",
            rejectionColumns = ", rejected_at, rejection_reason, supersedes_quiz_id",
            rejectionValues = ", now(), 'wrong_answer', $approvedId",
        )
        insertQuiz(
            connection,
            9005,
            "$approvedFingerprint-revision",
            "draft",
            rejectionColumns = ", supersedes_quiz_id",
            rejectionValues = ", $approvedId",
        )
        assertFailsWith<SQLException> {
            insertQuiz(connection, 9006, approvedFingerprint, "draft")
        }
        assertEquals(
            3,
            queryInt(connection, "SELECT count(*) FROM quiz_questions WHERE status = 'rejected'"),
        )
    }

    private fun insertQuiz(
        connection: Connection,
        id: Long,
        fingerprint: String,
        status: String,
        rejectionColumns: String = "",
        rejectionValues: String = "",
    ) {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO quiz_questions (
                    id, tag, difficulty, content_fingerprint, status, question_en, sentence_ko,
                    answer_explanation_en$rejectionColumns
                ) VALUES (
                    $id, 'particle_object', 'beginner', '$fingerprint', '$status', 'Choose.', '문장 $id',
                    'Explanation.'$rejectionValues
                )
                """.trimIndent(),
            )
            (0..3).forEach { index ->
                statement.execute(
                    """
                    INSERT INTO quiz_choices (quiz_question_id, choice_text, is_correct, sort_order)
                    VALUES ($id, '선택 $index', ${index == 0}, $index)
                    """.trimIndent(),
                )
            }
        }
    }

    private fun quizSnapshot(connection: Connection): List<String> =
        connection.createStatement().use { statement ->
            statement
                .executeQuery(
                    """
                    SELECT id, status, content_fingerprint, sentence_ko, updated_at
                    FROM quiz_questions
                    ORDER BY id
                    """.trimIndent(),
                ).use { resultSet ->
                    buildList {
                        while (resultSet.next()) {
                            add(
                                listOf(
                                    resultSet.getLong("id"),
                                    resultSet.getString("status"),
                                    resultSet.getString("content_fingerprint"),
                                    resultSet.getString("sentence_ko"),
                                    resultSet.getString("updated_at"),
                                ).joinToString("|"),
                            )
                        }
                    }
                }
        }

    private fun latestVersion(connection: Connection): String =
        connection.createStatement().use { statement ->
            statement
                .executeQuery(
                    """
                    SELECT version
                    FROM flyway_schema_history
                    WHERE success
                    ORDER BY installed_rank DESC
                    LIMIT 1
                    """.trimIndent(),
                ).use { resultSet ->
                    resultSet.next()
                    resultSet.getString(1)
                }
        }

    private fun queryInt(
        connection: Connection,
        sql: String,
    ): Int =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { resultSet ->
                resultSet.next()
                resultSet.getInt(1)
            }
        }

    private fun migrate(
        postgres: PostgreSQLContainer,
        target: String? = null,
    ) {
        val config =
            Flyway
                .configure()
                .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        if (target != null) {
            config.target(MigrationVersion.fromVersion(target))
        }
        config.load().migrate()
    }
}
