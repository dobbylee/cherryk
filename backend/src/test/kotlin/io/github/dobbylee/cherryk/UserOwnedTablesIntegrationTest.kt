package io.github.dobbylee.cherryk

import io.github.dobbylee.cherryk.support.UserOwnedTables
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@SpringBootTest
class UserOwnedTablesIntegrationTest(
    @Autowired private val jdbcClient: JdbcClient,
    @Autowired private val transactionManager: PlatformTransactionManager,
) : PostgreSqlIntegrationTest() {
    @Test
    fun `deleting a user reaches every table that holds user data`() {
        val owned = UserOwnedTables.read(jdbcClient, ALLOWED_SET_NULL)

        assertEquals(emptyList(), owned.problems)
        val known =
            setOf(
                "users",
                "user_identities",
                "corrections",
                "correction_mistakes",
                "quiz_attempts",
                "user_tag_stats",
                "learning_activities",
                "usage_counters",
                "usage_reservations",
                "auth_sessions",
                "auth_refresh_tokens",
                "user_roles",
                "auth_events",
            )
        assertTrue(owned.tables.containsAll(known), "Missing: ${known - owned.tables}")
    }

    @Test
    fun `a user column needs a cascading reference that cannot be skipped`() {
        TransactionTemplate(transactionManager).executeWithoutResult { status ->
            listOf(
                "ALTER TABLE auth_sessions ADD CONSTRAINT probe_owner_unique UNIQUE (id, user_id)",
                """
                CREATE TABLE probe_side_link (
                    user_id bigint NOT NULL,
                    session_id bigint REFERENCES auth_sessions (id) ON DELETE CASCADE
                )
                """,
                probeCompositeTable("probe_composite", sessionColumn = "session_id bigint NOT NULL"),
                // A NULL session disables the whole composite reference.
                probeCompositeTable("probe_nullable_composite", sessionColumn = "session_id bigint"),
            ).forEach { jdbcClient.sql(it.trimIndent()).update() }

            assertEquals(
                setOf(
                    "probe_side_link has user_id but is not deleted with the user",
                    "probe_nullable_composite has user_id but is not deleted with the user",
                ),
                UserOwnedTables.read(jdbcClient, ALLOWED_SET_NULL).problems.toSet(),
            )
            status.setRollbackOnly()
        }
    }

    private fun probeCompositeTable(
        name: String,
        sessionColumn: String,
    ) = """
        CREATE TABLE $name (
            user_id bigint NOT NULL,
            $sessionColumn,
            FOREIGN KEY (session_id, user_id) REFERENCES auth_sessions (id, user_id) ON DELETE CASCADE
        )
        """

    @Test
    fun `the check reports blocking, unexplained, and missing references`() {
        TransactionTemplate(transactionManager).executeWithoutResult { status ->
            listOf(
                "CREATE TABLE probe_blocking (id bigint CONSTRAINT probe_fk REFERENCES auth_sessions (id))",
                "CREATE TABLE probe_set_null (id bigint CONSTRAINT probe_fk REFERENCES users (id) ON DELETE SET NULL)",
                "CREATE TABLE probe_unlinked (user_id bigint)",
            ).forEach { jdbcClient.sql(it).update() }

            val problems =
                UserOwnedTables
                    .read(jdbcClient, ALLOWED_SET_NULL + ("probe_gone.probe_fk" to "test"))
                    .problems

            assertEquals(
                setOf(
                    "probe_blocking.probe_fk blocks deletion",
                    "probe_set_null.probe_fk keeps rows without a stated reason",
                    "probe_gone.probe_fk is an outdated exception",
                    "probe_unlinked has user_id but is not deleted with the user",
                ),
                problems.toSet(),
            )
            status.setRollbackOnly()
        }
    }
}

/** "table.constraint" to the reason the row may stay after the account is deleted. */
private val ALLOWED_SET_NULL = emptyMap<String, String>()
