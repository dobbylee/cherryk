package io.github.dobbylee.cherryk.support

import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID

/** Fills every table that is deleted with an account. Texts contain [marker], which no other account uses. */
class FullAccount(
    private val jdbcClient: JdbcClient,
    val userId: Long,
    val marker: String = "marker-${UUID.randomUUID()}",
) {
    val tokenHashes = List(2) { UUID.randomUUID().toString().replace("-", "").repeat(2) }

    fun fill(): FullAccount {
        run(
            """
            UPDATE users
            SET display_name = '$marker name', email = '$marker@example.com', email_verified = true,
                image = 'https://example.com/$marker', level = 'intermediate', last_seen_at = now()
            WHERE id = :userId
            """,
        )
        run("INSERT INTO user_roles (user_id, role, granted_by, granted_at, revoked_at) VALUES (:userId, 'admin', 'operator', now(), now())")
        run(
            """
            WITH device AS (
                INSERT INTO auth_sessions (user_id, login_method, device_name, created_at, last_used_at, expires_at)
                VALUES (:userId, 'google', '$marker device', now(), now(), now() + interval '90 days')
                RETURNING id
            ), tokens AS (
                INSERT INTO auth_refresh_tokens (session_id, generation, token_hash, issued_at, consumed_at)
                SELECT id, 1, decode('${tokenHashes[0]}', 'hex'), now(), now() FROM device
                UNION ALL
                SELECT id, 2, decode('${tokenHashes[1]}', 'hex'), now(), NULL FROM device
            )
            INSERT INTO auth_events (user_id, session_id, event_type, occurred_at)
            SELECT :userId, id, 'signed_in', now() FROM device
            """,
        )
        run(
            """
            WITH correction AS (
                INSERT INTO corrections (user_id, input_type, original_text, corrected_text, natural_text, explanation_en)
                VALUES (:userId, 'text', '$marker original', '$marker corrected', '$marker natural', '$marker because')
                RETURNING id
            ), mistakes AS (
                INSERT INTO correction_mistakes (
                    correction_id, tag, category_code, detail_tag, error_pattern,
                    original_part, corrected_part, explanation_en, severity
                )
                SELECT id, 'missing_word', 'particles', 'particle_other', 'omission',
                       '$marker part', '$marker fixed', '$marker why', 'major'
                FROM correction
                UNION ALL
                -- Like a row from an image that does not know categories.
                SELECT id, 'honorific', NULL, NULL, NULL, NULL, NULL, NULL, 'minor' FROM correction
            )
            INSERT INTO learning_activities (user_id, correction_id, occurred_at, local_date, time_zone)
            SELECT :userId, id, now(), '2026-12-25', 'Asia/Seoul' FROM correction
            """,
        )
        run("INSERT INTO user_tag_stats (user_id, tag, count, last_seen_at) VALUES (:userId, 'honorific', 3, now())")
        // One wrong and one right attempt.
        listOf(1, QUIZ_ANSWER).forEach { selected ->
            run(
                """
                WITH quiz AS (
                    INSERT INTO quiz_questions (
                        tag, category_code, detail_tag, difficulty, content_fingerprint, status,
                        question_en, sentence_ko, answer_explanation_en
                    ) VALUES (
                        'particle_object', 'particles', 'particle_object', 'beginner', gen_random_uuid()::text, 'retired',
                        '$marker question $selected', '$marker sentence $selected', '$marker answer-explanation'
                    )
                    RETURNING id
                ), choices AS (
                    INSERT INTO quiz_choices (quiz_question_id, choice_text, is_correct, sort_order)
                    SELECT quiz.id, '$marker quiz-$selected-choice-' || position, position = $QUIZ_ANSWER, position
                    FROM quiz, generate_series(0, 3) position
                    RETURNING id, quiz_question_id, is_correct, sort_order
                ), attempt AS (
                    INSERT INTO quiz_attempts (user_id, quiz_question_id, selected_choice_id, is_correct)
                    SELECT :userId, quiz_question_id, id, is_correct FROM choices WHERE sort_order = $selected
                    RETURNING id
                )
                INSERT INTO learning_activities (user_id, quiz_attempt_id, occurred_at) SELECT :userId, id, now() FROM attempt
                """,
            )
        }
        run("INSERT INTO usage_counters (user_id, usage_date, feature, units, updated_at) VALUES (:userId, '2026-12-25', 'correction', 2, now())")
        run("INSERT INTO usage_reservations (user_id, usage_date, feature, units, status) VALUES (:userId, '2026-12-25', 'correction', 1, 'committed')")
        return this
    }

    /** A Spring Session row from before the token sign-in. Signing in removes it, so add it afterwards. */
    fun addOldSession(): FullAccount {
        val oldSession = UUID.randomUUID()
        run(
            """
            INSERT INTO spring_session
            SELECT '$oldSession', '$oldSession', 0, 0, 1, 9000000000000, subject FROM user_identities WHERE user_id = :userId
            """,
        )
        run("INSERT INTO spring_session_attributes SELECT '$oldSession', 'attribute', '\\x00' FROM users WHERE id = :userId")
        return this
    }

    /** [length] characters in each of the two texts. */
    fun addCorrections(
        count: Int,
        length: Int,
    ) = run(
        """
        WITH added AS (
            INSERT INTO corrections (user_id, input_type, original_text, corrected_text)
            SELECT :userId, 'text', repeat('가', $length), repeat('나', $length) FROM generate_series(1, $count)
            RETURNING id
        )
        INSERT INTO correction_mistakes (correction_id, tag, category_code, original_part)
        SELECT id, 'spacing', 'spelling_spacing', id::text FROM added
        """,
    )

    private fun run(sql: String) {
        jdbcClient.sql(sql.trimIndent()).param("userId", userId).update()
    }

    companion object {
        const val QUIZ_ANSWER = 2
    }
}

/** Other tests share the database, and some expect no quiz attempts but their own. */
fun JdbcClient.deleteFullAccounts() {
    sql("DELETE FROM users WHERE display_name LIKE 'marker-%'").update()
}

/** All rows of [tables] as text, so that any difference shows. */
fun JdbcClient.contentsOf(tables: Set<String>): Map<String, List<String>> =
    tables.associateWith { table ->
        sql("SELECT to_jsonb(entry)::text FROM $table entry").query { row, _ -> row.getString(1) }.list().sorted()
    }
