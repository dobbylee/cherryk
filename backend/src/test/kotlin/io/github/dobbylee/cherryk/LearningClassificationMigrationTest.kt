package io.github.dobbylee.cherryk

import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.grammar.categoryOf
import io.github.dobbylee.cherryk.domain.grammar.compatible
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.MigrationVersion
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.MountableFile
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class LearningClassificationMigrationTest {
    @Test
    fun `V13 on an empty database matches the enums and constrains new columns`() {
        withPostgres { postgres ->
            migrate(postgres, "13")

            postgres.createConnection("").use { connection ->
                assertEquals(
                    LearningCategory.entries.map { listOf(it.databaseValue) },
                    rows(connection, "SELECT code FROM learning_categories ORDER BY sort_order"),
                )
                assertEquals(
                    DetailTag.entries.map { listOf(it.databaseValue, it.category.databaseValue) },
                    rows(connection, "SELECT code, category_code FROM learning_detail_tags ORDER BY sort_order"),
                )
                assertEquals(
                    listOf(listOf("correction_mistakes_correction_idx"), listOf("corrections_user_created_idx")),
                    rows(
                        connection,
                        """
                        SELECT indexname FROM pg_indexes
                        WHERE indexname IN ('corrections_user_created_idx', 'correction_mistakes_correction_idx')
                        ORDER BY indexname
                        """,
                    ),
                )

                // The previous image names none of the new columns.
                insertCorrection(connection)
                insertMistake(connection, 1, Mistake("particle_topic", "저", "저는"))
                insertQuiz(connection, 1, Quiz("particle_topic", "는"))
                insertQuiz(connection, 2, Quiz("word_choice", "도서관", vocabulary = true))
                listOf("correction_mistakes", "quiz_questions").forEach { table ->
                    assertTrue(classifications(connection, table).values.all { it == Classification(null, null, null) })
                    ErrorPattern.entries.forEach { pattern ->
                        update(connection, "UPDATE $table SET error_pattern = '${pattern.databaseValue}' WHERE id = 1")
                    }
                    listOf(
                        "category_code = 'unknown'",
                        "detail_tag = 'particle_topic'",
                        "category_code = 'word_choice', detail_tag = 'particle_topic'",
                        "error_pattern = 'unknown'",
                    ).forEach { invalid ->
                        assertFailsWith<SQLException>("$table accepted $invalid") {
                            update(connection, "UPDATE $table SET $invalid WHERE id = 1")
                        }
                    }
                }
                assertFailsWith<SQLException> {
                    update(
                        connection,
                        """
                        UPDATE quiz_questions
                        SET category_code = 'word_choice', detail_tag = 'word_collocation'
                        WHERE id = 2
                        """,
                    )
                }
            }
        }
    }

    @Test
    fun `V13 classifies V12 data without changing it and the reconcile script agrees`() {
        withPostgres { postgres ->
            migrate(postgres, "12")
            val before =
                postgres.createConnection("").use { connection ->
                    insertCorrection(connection)
                    MISTAKES.forEachIndexed { index, (mistake) -> insertMistake(connection, index + 1L, mistake) }
                    QUIZZES.forEachIndexed { index, (quiz) -> insertQuiz(connection, index + 1L, quiz) }
                    contentSnapshot(connection)
                }

            migrate(postgres, "13")

            postgres.createConnection("").use { connection ->
                assertEquals(before, contentSnapshot(connection))
                assertExpectedClassifications(connection)
                assertDomainAgrees(connection)

                // Rows the previous image writes after V13, brought in line by the script.
                listOf("correction_mistakes", "quiz_questions").forEach { table ->
                    update(
                        connection,
                        "UPDATE $table SET category_code = NULL, detail_tag = NULL, error_pattern = NULL",
                    )
                }
                reconcile(postgres)
                assertEquals(before, contentSnapshot(connection))
                assertExpectedClassifications(connection)

                val rowVersions = rowVersions(connection)
                reconcile(postgres)
                assertEquals(rowVersions, rowVersions(connection))
            }
        }
    }

    @Test
    fun `V13 rolls back when a stored tag is unknown`() {
        listOf<(Connection) -> Unit>(
            { insertMistake(it, 1, Mistake("retired_tag", "저", "저는")) },
            { insertQuiz(it, 1, Quiz("retired_tag", "는")) },
        ).forEach { insertUnknown ->
            withPostgres { postgres ->
                migrate(postgres, "12")
                postgres.createConnection("").use { connection ->
                    insertCorrection(connection)
                    insertUnknown(connection)
                }

                assertFailsWith<FlywayException> { migrate(postgres, "13") }

                postgres.createConnection("").use { connection ->
                    assertEquals(
                        listOf(listOf("f")),
                        rows(connection, "SELECT to_regclass('learning_categories') IS NOT NULL"),
                    )
                    assertEquals(
                        listOf(listOf("12")),
                        rows(connection, "SELECT max(version::int) FROM flyway_schema_history WHERE success"),
                    )
                }
            }
        }
    }

    @Test
    fun `reconcile script maps mismatched drafts again and only reports other mismatched quizzes`() {
        withPostgres { postgres ->
            migrate(postgres, "13")
            val stored = mutableMapOf<Long, Triple<GrammarTag, String, Classification>>()
            postgres.createConnection("").use { connection ->
                connection.autoCommit = false
                GrammarTag.entries.forEach { tag ->
                    listOf("draft", "approved", "retired").forEach { status ->
                        storedClassifications().forEach { classification ->
                            val id = stored.size + 1L
                            insertQuiz(connection, id, Quiz(tag.databaseValue, "정답", status), classification)
                            stored[id] = Triple(tag, status, classification)
                        }
                    }
                }
                connection.commit()
                connection.autoCommit = true
                val before = contentSnapshot(connection)

                val output = reconcile(postgres)

                assertEquals(before, contentSnapshot(connection))
                val after = classifications(connection, "quiz_questions")
                stored.forEach { (id, row) ->
                    val (tag, status, classification) = row
                    val expected =
                        if (status == "draft" && !fits(tag, classification)) tagOnly(tag) else classification
                    assertEquals(expected, after[id], "$tag $status $classification")
                }
                val mismatched =
                    stored
                        .filterValues { (tag, status, classification) ->
                            status != "draft" && !fits(tag, classification)
                        }.map { (id, row) ->
                            val (tag, status, classification) = row
                            listOf(
                                id,
                                status,
                                tag.databaseValue,
                                classification.category,
                                classification.detailTag.orEmpty(),
                                classification.errorPattern.orEmpty(),
                            ).joinToString("|")
                        }
                // Ids and codes only: no quiz text or answer.
                assertEquals(mismatched, output.lines().filter { '|' in it })

                val rowVersions = rowVersions(connection)
                assertEquals(mismatched, reconcile(postgres).lines().filter { '|' in it })
                assertEquals(rowVersions, rowVersions(connection))
            }
        }
    }

    private fun storedClassifications(): List<Classification> =
        DetailTag.entries.flatMap { detailTag ->
            (listOf(null) + ErrorPattern.entries).map { pattern ->
                Classification(
                    detailTag.category.databaseValue,
                    detailTag.databaseValue,
                    pattern?.databaseValue,
                )
            }
        } +
            LearningCategory.entries.flatMap { category ->
                listOf(null, "omission").map { Classification(category.databaseValue, null, it) }
            }

    private fun fits(
        tag: GrammarTag,
        classification: Classification,
    ): Boolean =
        if (classification.detailTag == null) {
            // A tag that maps to exactly one detail tag never leaves it empty.
            tagOnly(tag).detailTag == null &&
                classification.category == categoryOf(null, tag).databaseValue &&
                (classification.errorPattern == "omission") == (tag == GrammarTag.MISSING_WORD)
        } else {
            compatible(
                tag,
                DetailTag.fromDatabase(classification.detailTag),
                classification.errorPattern?.let(ErrorPattern::fromDatabase),
            )
        }

    private fun tagOnly(tag: GrammarTag): Classification =
        QUIZZES.single { (quiz) -> quiz.tag == tag.databaseValue && quiz.answer == "정답" }.second

    private fun assertExpectedClassifications(connection: Connection) {
        val mistakes = classifications(connection, "correction_mistakes")
        MISTAKES.forEachIndexed { index, (mistake, expected) ->
            assertEquals(expected, mistakes[index + 1L], mistake.toString())
        }
        val quizzes = classifications(connection, "quiz_questions")
        QUIZZES.forEachIndexed { index, (quiz, expected) ->
            assertEquals(expected, quizzes[index + 1L], quiz.toString())
        }
    }

    private fun assertDomainAgrees(connection: Connection) {
        listOf("correction_mistakes", "quiz_questions").forEach { table ->
            val rows = rows(connection, "SELECT tag, category_code, detail_tag, error_pattern FROM $table")
            assertEquals(GrammarTag.entries.toSet(), rows.map { GrammarTag.fromDatabase(it[0]!!) }.toSet())
            rows.forEach { (tagCode, category, detailCode, patternCode) ->
                val tag = GrammarTag.fromDatabase(tagCode!!)
                val detailTag = detailCode?.let(DetailTag::fromDatabase)
                assertEquals(category, categoryOf(detailTag, tag).databaseValue)
                assertTrue(compatible(tag, detailTag, patternCode?.let(ErrorPattern::fromDatabase)))
            }
        }
    }

    /** Everything V13 and the reconcile script must leave alone. */
    private fun contentSnapshot(connection: Connection): List<List<List<String?>>> =
        listOf(
            """
            SELECT id, correction_id, tag, original_part, corrected_part, explanation_en, severity, created_at
            FROM correction_mistakes ORDER BY id
            """,
            """
            SELECT id, tag, quiz_type, difficulty, content_fingerprint, status, question_en, sentence_ko,
                   answer_explanation_en, source, supersedes_quiz_id, created_at, updated_at
            FROM quiz_questions ORDER BY id
            """,
            "SELECT * FROM quiz_choices ORDER BY id",
            "SELECT * FROM quiz_learning_targets ORDER BY id",
            "SELECT * FROM corrections ORDER BY id",
        ).map { rows(connection, it) }

    private fun rowVersions(connection: Connection): List<List<String?>> =
        rows(
            connection,
            """
            SELECT 'mistake', id, xmin, ctid FROM correction_mistakes
            UNION ALL
            SELECT 'quiz', id, xmin, ctid FROM quiz_questions
            ORDER BY 1, 2
            """,
        )

    private fun classifications(
        connection: Connection,
        table: String,
    ): Map<Long, Classification> =
        rows(connection, "SELECT id, category_code, detail_tag, error_pattern FROM $table")
            .associate { (id, category, detailTag, pattern) ->
                id!!.toLong() to Classification(category, detailTag, pattern)
            }

    private fun insertCorrection(connection: Connection) {
        update(connection, "INSERT INTO users (id, display_name) VALUES (1, 'Classification fixture')")
        update(
            connection,
            """
            INSERT INTO corrections (id, user_id, input_type, original_text, corrected_text)
            VALUES (1, 1, 'text', '원문', '교정')
            """,
        )
    }

    private fun insertMistake(
        connection: Connection,
        id: Long,
        mistake: Mistake,
    ) {
        connection
            .prepareStatement(
                """
                INSERT INTO correction_mistakes (id, correction_id, tag, original_part, corrected_part)
                VALUES (?, 1, ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                statement.setLong(1, id)
                statement.setString(2, mistake.tag)
                statement.setString(3, mistake.originalPart)
                statement.setString(4, mistake.correctedPart)
                statement.executeUpdate()
            }
    }

    private fun insertQuiz(
        connection: Connection,
        id: Long,
        quiz: Quiz,
        classification: Classification? = null,
    ) {
        // Without a classification this is exactly what the previous image sends.
        val columns = if (classification == null) "" else ", category_code, detail_tag, error_pattern"
        val values = if (classification == null) "" else ", ?, ?, ?"
        connection
            .prepareStatement(
                """
                INSERT INTO quiz_questions (
                    id, tag, quiz_type, difficulty, content_fingerprint, status, question_en, sentence_ko,
                    answer_explanation_en, updated_at$columns
                ) VALUES (?, ?, ?, 'beginner', ?, ?, 'Choose.', ?, 'Explanation.', '2026-01-02T03:04:05Z'$values)
                """.trimIndent(),
            ).use { statement ->
                statement.setLong(1, id)
                statement.setString(2, quiz.tag)
                statement.setString(3, if (quiz.vocabulary) "vocabulary" else "grammar")
                statement.setString(4, "fingerprint-$id")
                statement.setString(5, quiz.status)
                statement.setString(6, if (quiz.vocabulary) null else "문장 $id")
                classification?.let {
                    statement.setString(7, it.category)
                    statement.setString(8, it.detailTag)
                    statement.setString(9, it.errorPattern)
                }
                statement.executeUpdate()
            }
        connection
            .prepareStatement(
                """
                INSERT INTO quiz_choices (quiz_question_id, choice_text, is_correct, sort_order)
                VALUES (?, ?, ?, ?)
                """.trimIndent(),
            ).use { statement ->
                // Wrong choices are particles too, so only the correct one may decide.
                listOf("에서", quiz.answer, "만", "을").forEachIndexed { index, text ->
                    statement.setLong(1, id)
                    statement.setString(2, text ?: "오답")
                    statement.setBoolean(3, index == 1 && quiz.answer != null)
                    statement.setInt(4, index)
                    statement.addBatch()
                }
                statement.executeBatch()
            }
        connection
            .prepareStatement(
                """
                INSERT INTO quiz_learning_targets (quiz_question_id, quiz_type, tag, target_key, target_digest)
                VALUES (?, ?, ?, ?, encode(sha256(convert_to(?, 'UTF8')), 'hex'))
                """.trimIndent(),
            ).use { statement ->
                statement.setLong(1, id)
                statement.setString(2, if (quiz.vocabulary) "vocabulary" else "grammar")
                statement.setString(3, quiz.tag)
                statement.setString(4, "target-$id")
                statement.setString(5, "target-$id")
                statement.executeUpdate()
            }
    }

    private fun reconcile(postgres: PostgreSQLContainer): String {
        postgres.copyFileToContainer(MountableFile.forHostPath(RECONCILE_SCRIPT), "/tmp/reconcile-learning.sql")
        val result =
            postgres.execInContainer(
                "psql",
                "--no-psqlrc",
                "--tuples-only",
                "--no-align",
                "--set=ON_ERROR_STOP=1",
                "--username=${postgres.username}",
                "--dbname=${postgres.databaseName}",
                "--file=/tmp/reconcile-learning.sql",
            )
        assertEquals(0, result.exitCode, result.stderr)
        return result.stdout
    }

    private fun rows(
        connection: Connection,
        sql: String,
    ): List<List<String?>> =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql.trimIndent()).use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add((1..resultSet.metaData.columnCount).map(resultSet::getString))
                    }
                }
            }
        }

    private fun update(
        connection: Connection,
        sql: String,
    ) {
        connection.createStatement().use { it.executeUpdate(sql.trimIndent()) }
    }

    private fun withPostgres(block: (PostgreSQLContainer) -> Unit) {
        PostgreSQLContainer(TEST_POSTGRES_IMAGE).use { postgres ->
            postgres.start()
            block(postgres)
        }
    }

    private fun migrate(
        postgres: PostgreSQLContainer,
        target: String,
    ) {
        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .target(MigrationVersion.fromVersion(target))
            .load()
            .migrate()
    }

    private companion object {
        /** Gradle runs tests from the backend directory. */
        val RECONCILE_SCRIPT: Path = Path.of("../ops/reconcile-learning.sql").toAbsolutePath().normalize()

        val PARTICLE_FORMS =
            mapOf(
                "particle_subject" to listOf("이", "가", "께서"),
                "particle_topic" to listOf("은", "는"),
                "particle_object" to listOf("을", "를"),
                "particle_location" to listOf("에", "에서", "로", "으로", "에게", "한테", "께"),
                "particle_other" to listOf("도", "만", "의", "와", "과", "하고", "부터", "까지"),
            )

        val MISTAKES: List<Pair<Mistake, Classification>> =
            listOf(
                // One plain substitution per tag: the pattern is never guessed.
                Mistake("particle_subject", "물은", "물이") to Classification("particles", "particle_subject", null),
                Mistake("particle_topic", "제가", "저는") to Classification("particles", "particle_topic", null),
                Mistake("particle_object", "밥이", "밥을") to Classification("particles", "particle_object", null),
                Mistake("particle_location", "집을", "집에") to Classification("particles", "particle_location", null),
                Mistake("verb_conjugation", "먹아요", "먹어요") to Classification("verb_endings", null, null),
                Mistake("honorific", "먹어요", "드세요") to Classification("politeness_style", null, null),
                Mistake("spacing", "할수있다", "할 수 있다") to Classification("spelling_spacing", "spacing", null),
                Mistake("word_choice", "보다", "읽다") to Classification("word_choice", null, null),
                Mistake("sentence_order", "가요 학교에", "학교에 가요") to
                    Classification("sentence_structure", "word_order", null),
                Mistake("missing_word", "집", "가요") to Classification("word_choice", null, "omission"),
                Mistake("unnatural", "나는 배고픔", "배고파요") to
                    Classification("politeness_style", "naturalness", null),
                // Sharing a prefix is not enough; the rest must be exactly a particle.
                Mistake("particle_location", "학교에", "학교에서") to
                    Classification("particles", "particle_location", null),
                Mistake("particle_location", "저에", "저에게") to
                    Classification("particles", "particle_location", null),
                Mistake("particle_location", "학교에서", "학교에") to
                    Classification("particles", "particle_location", null),
                Mistake("particle_topic", "저", "저는") to Classification("particles", "particle_topic", "omission"),
                Mistake("particle_topic", "저는", "저") to Classification("particles", "particle_topic", "addition"),
                Mistake("particle_topic", "저", "저 는") to Classification("particles", "particle_topic", null),
                Mistake("particle_topic", "저", "저") to Classification("particles", "particle_topic", null),
                // The prefix rules are for particles only.
                Mistake("word_choice", "저", "저는") to Classification("word_choice", null, null),
                Mistake("verb_conjugation", "저는", "저") to Classification("verb_endings", null, null),
                // Tags without a pattern win over every other rule.
                Mistake("spacing", "", " ") to Classification("spelling_spacing", "spacing", null),
                Mistake("sentence_order", "안", "") to Classification("sentence_structure", "word_order", null),
                Mistake("unnatural", "", "좀") to Classification("politeness_style", "naturalness", null),
                // Empty and NULL parts.
                Mistake("particle_object", "", "을") to Classification("particles", "particle_object", "omission"),
                Mistake("particle_object", "을", "") to Classification("particles", "particle_object", "addition"),
                Mistake("particle_object", "", "") to Classification("particles", "particle_object", null),
                Mistake("honorific", "", "께서는") to Classification("politeness_style", null, "omission"),
                Mistake("word_choice", "정말", "") to Classification("word_choice", null, "addition"),
                Mistake("particle_object", null, "을") to Classification("particles", "particle_object", null),
                Mistake("particle_object", "을", null) to Classification("particles", "particle_object", null),
                Mistake("particle_object", null, null) to Classification("particles", "particle_object", null),
                Mistake("missing_word", null, "는") to Classification("word_choice", null, "omission"),
                Mistake("missing_word", "저", null) to Classification("word_choice", null, "omission"),
                Mistake("missing_word", "", "") to Classification("word_choice", null, "omission"),
                // LIKE wildcards in learner text are literal characters.
                Mistake("particle_topic", "저%", "저는") to Classification("particles", "particle_topic", null),
                Mistake("particle_topic", "_", "저는") to Classification("particles", "particle_topic", null),
                Mistake("particle_topic", "%", "%는") to Classification("particles", "particle_topic", "omission"),
                Mistake("particle_topic", "a_b는", "a_b") to Classification("particles", "particle_topic", "addition"),
                Mistake("missing_word", "%", "저는") to Classification("word_choice", null, "omission"),
                Mistake("missing_word", "100%", "100%를") to
                    Classification("particles", "particle_object", "omission"),
                // missing_word: words, spaces before a particle, and near misses stay unspecified.
                Mistake("missing_word", "", "학교") to Classification("word_choice", null, "omission"),
                Mistake("missing_word", "저", "저 는") to Classification("word_choice", null, "omission"),
                Mistake("missing_word", "학교에", "학교에서") to Classification("word_choice", null, "omission"),
                Mistake("missing_word", "저는", "저") to Classification("word_choice", null, "omission"),
            ) +
                PARTICLE_FORMS.flatMap { (detailTag, forms) ->
                    forms.flatMap { form ->
                        listOf(
                            Mistake("missing_word", "", form) to Classification("particles", detailTag, "omission"),
                            Mistake("missing_word", "친구", "친구$form") to
                                Classification("particles", detailTag, "omission"),
                        )
                    }
                }

        val QUIZZES: List<Pair<Quiz, Classification>> =
            listOf(
                Quiz("particle_subject", "정답") to Classification("particles", "particle_subject", null),
                Quiz("particle_topic", "정답", "draft") to Classification("particles", "particle_topic", null),
                Quiz("particle_object", "정답", "retired") to Classification("particles", "particle_object", null),
                Quiz("particle_location", "정답") to Classification("particles", "particle_location", null),
                Quiz("verb_conjugation", "정답") to Classification("verb_endings", null, null),
                Quiz("honorific", "정답") to Classification("politeness_style", null, null),
                Quiz("spacing", "정답") to Classification("spelling_spacing", "spacing", null),
                Quiz("word_choice", "정답") to Classification("word_choice", null, null),
                Quiz("sentence_order", "정답") to Classification("sentence_structure", "word_order", null),
                Quiz("missing_word", "정답") to Classification("word_choice", null, "omission"),
                Quiz("unnatural", "정답") to Classification("politeness_style", "naturalness", null),
                Quiz("word_choice", "도서관", vocabulary = true) to
                    Classification("word_choice", "word_meaning", null),
                // A quiz has no learner text, so only missing_word sets a pattern.
                Quiz("particle_topic", "는") to Classification("particles", "particle_topic", null),
                Quiz("missing_word", "_") to Classification("word_choice", null, "omission"),
                // Without a correct choice the missing part is unknown.
                Quiz("missing_word", null, "retired") to Classification("word_choice", null, "omission"),
            ) +
                PARTICLE_FORMS.flatMap { (detailTag, forms) ->
                    forms.map { Quiz("missing_word", it) to Classification("particles", detailTag, "omission") }
                }
    }
}

private data class Mistake(
    val tag: String,
    val originalPart: String?,
    val correctedPart: String?,
)

private data class Quiz(
    val tag: String,
    val answer: String?,
    val status: String = "approved",
    val vocabulary: Boolean = false,
)

private data class Classification(
    val category: String?,
    val detailTag: String?,
    val errorPattern: String?,
)
