package io.github.dobbylee.cherryk

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AuthSessionsAndRolesMigrationTest {
    @Test
    fun `V14 only adds empty tables and keeps existing data and columns`() {
        withPostgres { postgres ->
            migrate(postgres, target = "13")
            postgres.createConnection("").use(::insertExistingData)
            val (columnsBefore, rowsBefore) =
                postgres.createConnection("").use { columns(it) to rowDigests(it) }

            migrate(postgres, target = "14")

            postgres.createConnection("").use { connection ->
                val columnsAfter = columns(connection)
                assertEquals(columnsBefore, columnsAfter.filterKeys { it !in NEW_TABLES })
                assertEquals(NEW_TABLES, columnsAfter.keys - columnsBefore.keys)

                val rowsAfter = rowDigests(connection)
                assertEquals(rowsBefore, rowsAfter.filterKeys { it !in NEW_TABLES })
                NEW_TABLES.forEach { table ->
                    assertEquals(0, queryInt(connection, "SELECT count(*) FROM $table"), table)
                }
            }
        }
    }

    @Test
    fun `V14 constraints reject invalid rows`() {
        withPostgres { postgres ->
            migrate(postgres, target = "14")
            postgres.createConnection("").use { connection ->
                execute(connection, "INSERT INTO users (id, display_name) VALUES (1, 'Learner')")
                execute(connection, session(id = 10))
                execute(connection, token(session = 10, generation = 1, hash = "aa", consumed = "now()"))
                execute(connection, token(session = 10, generation = 2, hash = "bb"))
                execute(connection, session(id = 11, device = "x".repeat(80), method = "local"))
                execute(connection, role("admin", "bootstrap"))
                EVENT_TYPES.forEach { execute(connection, event(it)) }

                listOf(
                    "auth_sessions_login_method_check" to session(id = 12, method = "github"),
                    "auth_sessions_device_name_check" to session(id = 12, device = ""),
                    "auth_sessions_device_name_check" to session(id = 12, device = "x".repeat(81)),
                    "auth_sessions_expiry_check" to session(id = 12, expires = "now()"),
                    "auth_sessions_user_id_fkey" to session(id = 12, user = 2),
                    "auth_refresh_tokens_one_active_unique" to token(session = 10, generation = 3, hash = "cc"),
                    "auth_refresh_tokens_session_generation_unique" to
                        token(session = 10, generation = 1, hash = "cc", consumed = "now()"),
                    "auth_refresh_tokens_hash_unique" to token(session = 11, generation = 1, hash = "bb"),
                    "auth_refresh_tokens_generation_check" to token(session = 11, generation = 0, hash = "cc"),
                    "auth_refresh_tokens_hash_length_check" to
                        token(session = 11, generation = 1, hash = "cc", length = 31),
                    "auth_refresh_tokens_session_id_fkey" to token(session = 12, generation = 1, hash = "cc"),
                    "user_roles_pk" to role("admin", "operator"),
                    "user_roles_role_check" to role("owner", "operator"),
                    "user_roles_granted_by_check" to role("admin", "migration"),
                    "auth_events_type_check" to event("unknown"),
                ).forEach { (constraint, sql) ->
                    val failure = assertFailsWith<SQLException>(sql) { execute(connection, sql) }
                    assertEquals(true, failure.message?.contains("\"$constraint\""), "$constraint: ${failure.message}")
                }

                execute(connection, "DELETE FROM users WHERE id = 1")
                NEW_TABLES.forEach { table ->
                    assertEquals(0, queryInt(connection, "SELECT count(*) FROM $table"), table)
                }
            }
        }
    }

    private fun insertExistingData(connection: Connection) {
        execute(connection, "INSERT INTO users (id, display_name, email) VALUES (1001, 'Existing', 'a@example.com')")
        execute(
            connection,
            """
            INSERT INTO user_identities (issuer, subject, user_id)
            VALUES ('https://accounts.google.com', 'existing-subject', 1001)
            """.trimIndent(),
        )
        execute(
            connection,
            """
            INSERT INTO spring_session (
                primary_id, session_id, creation_time, last_access_time,
                max_inactive_interval, expiry_time, principal_name
            ) VALUES (gen_random_uuid(), gen_random_uuid(), 1, 1, 1, 1, 'existing-subject')
            """.trimIndent(),
        )
        execute(
            connection,
            """
            INSERT INTO corrections (id, user_id, input_type, original_text, corrected_text)
            VALUES (2001, 1001, 'text', '원문', '교정')
            """.trimIndent(),
        )
        execute(
            connection,
            """
            INSERT INTO learning_activities (user_id, correction_id, occurred_at)
            VALUES (1001, 2001, now())
            """.trimIndent(),
        )
        execute(
            connection,
            """
            INSERT INTO usage_reservations (user_id, usage_date, feature, units, status)
            VALUES (1001, '2026-12-25', 'correction', 1, 'committed')
            """.trimIndent(),
        )
    }

    private fun session(
        id: Long,
        user: Long = 1,
        method: String = "google",
        device: String = "Chrome on macOS",
        expires: String = "now() + interval '90 days'",
    ) = """
        INSERT INTO auth_sessions (id, user_id, login_method, device_name, created_at, last_used_at, expires_at)
        VALUES ($id, $user, '$method', '$device', now(), now(), $expires)
        """.trimIndent()

    private fun token(
        session: Long,
        generation: Int,
        hash: String,
        length: Int = 32,
        consumed: String = "NULL",
    ) = """
        INSERT INTO auth_refresh_tokens (session_id, generation, token_hash, issued_at, consumed_at)
        VALUES ($session, $generation, decode(repeat('$hash', $length), 'hex'), now(), $consumed)
        """.trimIndent()

    private fun role(
        role: String,
        grantedBy: String,
    ) = "INSERT INTO user_roles (user_id, role, granted_by, granted_at) VALUES (1, '$role', '$grantedBy', now())"

    private fun event(type: String) =
        "INSERT INTO auth_events (user_id, session_id, event_type, occurred_at) VALUES (1, 999, '$type', now())"

    private fun columns(connection: Connection): Map<String, String> =
        queryPairs(
            connection,
            """
            SELECT table_name,
                   string_agg(concat_ws(':', column_name, data_type, is_nullable, column_default), ',' ORDER BY ordinal_position)
            FROM information_schema.columns
            WHERE table_schema = 'public'
            GROUP BY table_name
            """.trimIndent(),
        )

    private fun rowDigests(connection: Connection): Map<String, String> =
        (columns(connection).keys - "flyway_schema_history").associateWith { table ->
            queryPairs(
                connection,
                "SELECT count(*)::text, coalesce(md5(string_agg(t::text, ',' ORDER BY t::text)), '') FROM $table t",
            ).entries.single().toString()
        }

    private fun queryPairs(
        connection: Connection,
        sql: String,
    ): Map<String, String> =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { resultSet ->
                buildMap {
                    while (resultSet.next()) {
                        put(resultSet.getString(1), resultSet.getString(2))
                    }
                }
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

    private fun execute(
        connection: Connection,
        sql: String,
    ) {
        connection.createStatement().use { it.execute(sql) }
    }

    private fun migrate(
        postgres: PostgreSQLContainer,
        target: String,
    ) {
        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .target(target)
            .load()
            .migrate()
    }

    private fun withPostgres(block: (PostgreSQLContainer) -> Unit) {
        val postgres = PostgreSQLContainer(TEST_POSTGRES_IMAGE)
        postgres.start()
        try {
            block(postgres)
        } finally {
            postgres.stop()
        }
    }
}

private val NEW_TABLES = setOf("auth_sessions", "auth_refresh_tokens", "user_roles", "auth_events")

private val EVENT_TYPES =
    listOf(
        "signed_in",
        "signed_out",
        "session_revoked",
        "refresh_reuse_detected",
        "admin_granted",
        "admin_revoked",
        "data_exported",
    )
