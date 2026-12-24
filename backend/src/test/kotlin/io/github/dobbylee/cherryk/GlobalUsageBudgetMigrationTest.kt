package io.github.dobbylee.cherryk

import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.junit.jupiter.api.Test
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.Connection
import java.sql.SQLException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class GlobalUsageBudgetMigrationTest {
    @Test
    fun `V12 creates an empty global counter table on an empty database`() {
        withPostgres { postgres ->
            migrate(postgres, target = null)

            postgres.createConnection("").use { connection ->
                assertEquals(emptyList(), globalRows(connection))
                assertV12Applied(connection)
                assertFailsWith<SQLException> {
                    connection.createStatement().use {
                        it.execute(
                            """
                            INSERT INTO global_usage_counters (usage_date, feature, units)
                            VALUES ('2026-07-24', 'ocr', -1)
                            """.trimIndent(),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `V12 seeds global counters from existing per-user usage`() {
        withPostgres { postgres ->
            migrate(postgres, target = "10")
            postgres.createConnection("").use(::insertExistingUsage)

            migrate(postgres, target = null)

            postgres.createConnection("").use { connection ->
                assertEquals(
                    listOf(
                        GlobalRow("2026-07-24", "correction", 5),
                        GlobalRow("2026-07-24", "ocr", 1),
                        GlobalRow("2026-07-25", "correction", 0),
                    ),
                    globalRows(connection),
                )
                // Per-user counters and reservations are preserved unchanged.
                assertEquals(4, queryInt(connection, "SELECT count(*) FROM usage_counters"))
                assertEquals(1, queryInt(connection, "SELECT count(*) FROM usage_reservations"))
                assertV12Applied(connection)
            }
        }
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

    private fun migrate(
        postgres: PostgreSQLContainer,
        target: String?,
    ) {
        Flyway
            .configure()
            .dataSource(postgres.jdbcUrl, postgres.username, postgres.password)
            .apply { if (target != null) target(MigrationVersion.fromVersion(target)) }
            .load()
            .migrate()
    }

    private fun insertExistingUsage(connection: Connection) {
        connection.createStatement().use { statement ->
            statement.execute(
                """
                INSERT INTO users (id, display_name)
                VALUES (2001, 'Global seed one'), (2002, 'Global seed two')
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO usage_counters (user_id, usage_date, feature, units, updated_at)
                VALUES
                    (2001, '2026-07-24', 'correction', 2, '2026-07-24T10:00:00Z'),
                    (2002, '2026-07-24', 'correction', 3, '2026-07-24T11:00:00Z'),
                    (2001, '2026-07-24', 'ocr', 1, '2026-07-24T12:00:00Z'),
                    (2002, '2026-07-25', 'correction', 0, '2026-07-25T12:00:00Z')
                """.trimIndent(),
            )
            statement.execute(
                """
                INSERT INTO usage_reservations (user_id, usage_date, feature, units, status)
                VALUES (2002, '2026-07-24', 'correction', 1, 'reserved')
                """.trimIndent(),
            )
        }
    }

    private fun assertV12Applied(connection: Connection) {
        assertEquals(
            1,
            queryInt(
                connection,
                """
                SELECT count(*)
                FROM flyway_schema_history
                WHERE success = true
                  AND version = '12'
                  AND script = 'V12__global_usage_budget.sql'
                """.trimIndent(),
            ),
        )
    }

    private fun globalRows(connection: Connection): List<GlobalRow> =
        connection.createStatement().use { statement ->
            statement
                .executeQuery(
                    """
                    SELECT usage_date::text, feature, units
                    FROM global_usage_counters
                    ORDER BY usage_date, feature
                    """.trimIndent(),
                ).use { resultSet ->
                    buildList {
                        while (resultSet.next()) {
                            add(GlobalRow(resultSet.getString(1), resultSet.getString(2), resultSet.getLong(3)))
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
}

private data class GlobalRow(
    val usageDate: String,
    val feature: String,
    val units: Long,
)
