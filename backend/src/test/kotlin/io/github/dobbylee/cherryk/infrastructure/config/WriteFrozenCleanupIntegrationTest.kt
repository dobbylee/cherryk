package io.github.dobbylee.cherryk.infrastructure.config

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import kotlin.test.assertEquals

@SpringBootTest(properties = ["cherryk.maintenance.mode=write-frozen"])
class WriteFrozenCleanupIntegrationTest(
    @Autowired private val job: AuthRecordCleanupJob,
    @Autowired private val jdbcClient: JdbcClient,
) : PostgreSqlIntegrationTest() {
    @Test
    fun `accounts are not deleted while data is frozen, but expired sessions are`() {
        val userId =
            jdbcClient
                .sql(
                    """
                    INSERT INTO users (created_at, last_seen_at)
                    VALUES (now() - interval '2 days', now() - interval '2 days') RETURNING id
                    """.trimIndent(),
                ).query(Long::class.java)
                .single()
        run("INSERT INTO auth_events (user_id, event_type, occurred_at) VALUES (:userId, 'signed_in', now() - interval '2 days')", userId)
        run(
            """
            INSERT INTO auth_sessions (user_id, login_method, device_name, created_at, last_used_at, expires_at)
            VALUES (:userId, 'local', 'device', now() - interval '91 days', now() - interval '91 days', now() - interval '1 day')
            """.trimIndent(),
            userId,
        )

        job.run()

        assertEquals(1, count("users WHERE id = :userId", userId))
        assertEquals(0, count("auth_sessions WHERE user_id = :userId", userId))
        run("DELETE FROM users WHERE id = :userId", userId)
    }

    private fun run(
        sql: String,
        userId: Long,
    ) = jdbcClient.sql(sql).param("userId", userId).update()

    private fun count(
        from: String,
        userId: Long,
    ): Int = jdbcClient.sql("SELECT count(*) FROM $from").param("userId", userId).query(Int::class.java).single()
}
