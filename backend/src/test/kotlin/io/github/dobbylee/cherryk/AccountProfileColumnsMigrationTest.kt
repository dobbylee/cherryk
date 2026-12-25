package io.github.dobbylee.cherryk

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AccountProfileColumnsMigrationTest {
    @Test
    fun `V15 only adds two empty columns to users`() {
        withPostgres { postgres ->
            migrate(postgres, target = "14")
            postgres.createConnection("").use { connection ->
                execute(
                    connection,
                    """
                    INSERT INTO users (id, display_name, email, email_verified, level, last_seen_at) VALUES
                        (1001, 'Existing', 'existing@example.com', true, 'intermediate', now()),
                        (1002, NULL, NULL, false, 'beginner', NULL)
                    """.trimIndent(),
                )
                execute(
                    connection,
                    """
                    INSERT INTO auth_sessions (user_id, login_method, device_name, created_at, last_used_at, expires_at)
                    VALUES (1001, 'google', 'Chrome on macOS', now(), now(), now() + interval '90 days')
                    """.trimIndent(),
                )
            }
            val (columnsBefore, usersBefore) =
                postgres.createConnection("").use { queryList(it, COLUMNS) to queryList(it, USERS) }

            migrate(postgres, target = "15")

            postgres.createConnection("").use { connection ->
                assertEquals(
                    listOf(
                        "users.age_confirmed_at timestamp with time zone YES <none>",
                        "users.time_zone text YES <none>",
                    ),
                    queryList(connection, COLUMNS) - columnsBefore.toSet(),
                )
                assertEquals(emptyList(), columnsBefore - queryList(connection, COLUMNS).toSet())
                assertEquals(usersBefore, queryList(connection, USERS))
                assertEquals(listOf("1"), queryList(connection, "SELECT count(*) FROM auth_sessions"))
                assertEquals(
                    listOf("0"),
                    queryList(connection, "SELECT count(*) FROM users WHERE num_nonnulls(time_zone, age_confirmed_at) > 0"),
                )
            }
        }
    }

    @Test
    fun `V15 rejects a blank time zone and accepts none`() {
        withPostgres { postgres ->
            migrate(postgres, target = "15")
            postgres.createConnection("").use { connection ->
                execute(connection, "INSERT INTO users (id, time_zone) VALUES (1, 'Europe/Paris'), (2, NULL)")
                listOf("", "  ").forEach { blank ->
                    val failure =
                        assertFailsWith<SQLException> {
                            execute(connection, "UPDATE users SET time_zone = '$blank' WHERE id = 1")
                        }
                    assertContains(failure.message.orEmpty(), "\"users_time_zone_check\"")
                }
                execute(connection, "UPDATE users SET time_zone = NULL WHERE id = 1")
            }
        }
    }

    @Test
    fun `V15 gives up on a locked table without a trace and succeeds later`() {
        withPostgres { postgres ->
            migrate(postgres, target = "14")
            postgres.createConnection("").use { connection ->
                val columnsBefore = queryList(connection, COLUMNS)
                postgres.createConnection("").use { reader ->
                    reader.autoCommit = false
                    queryList(reader, "SELECT count(*) FROM users")

                    val failure = assertFailsWith<FlywayException> { migrate(postgres, target = "15") }
                    val causes = generateSequence<Throwable>(failure) { it.cause }
                    assertTrue(causes.any { it is SQLException && it.sqlState == LOCK_NOT_AVAILABLE })
                    assertEquals(columnsBefore, queryList(connection, COLUMNS))
                    assertEquals(
                        listOf("14"),
                        queryList(connection, "SELECT max(version::int) FROM flyway_schema_history"),
                    )
                }

                migrate(postgres, target = "15")
                assertEquals(columnsBefore.size + 2, queryList(connection, COLUMNS).size)
            }
        }
    }

    private fun queryList(
        connection: Connection,
        sql: String,
    ): List<String> =
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { resultSet ->
                buildList {
                    while (resultSet.next()) {
                        add(resultSet.getString(1))
                    }
                }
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

private const val LOCK_NOT_AVAILABLE = "55P03"

private val COLUMNS =
    """
    SELECT concat(table_name, '.', column_name, ' ', data_type, ' ', is_nullable, ' ', coalesce(column_default, '<none>'))
    FROM information_schema.columns
    WHERE table_schema = 'public'
    ORDER BY 1
    """.trimIndent()

// Only the columns that existed before V15.
private val USERS =
    """
    SELECT concat_ws('|', id, display_name, email, email_verified, image, level, explanation_language,
                     created_at, updated_at, last_seen_at)
    FROM users
    ORDER BY id
    """.trimIndent()
