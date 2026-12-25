package io.github.dobbylee.cherryk.infrastructure.persistence.auth

import io.github.dobbylee.cherryk.application.auth.AdminRoleStore
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.ZoneOffset

class JdbcAdminRoleStore(
    private val jdbcClient: JdbcClient,
) : AdminRoleStore {
    // A concurrent first grant waits here for the other transaction to finish.
    override fun grantFirst(
        userId: Long,
        issuer: String,
        subject: String,
        now: Instant,
    ): Boolean =
        jdbcClient
            .sql(
                """
                INSERT INTO user_roles (user_id, role, granted_by, granted_at)
                SELECT user_id, 'admin', 'bootstrap', :now
                FROM user_identities
                WHERE user_id = :userId AND issuer = :issuer AND subject = :subject
                ON CONFLICT (user_id, role) DO NOTHING
                """.trimIndent(),
            ).param("userId", userId)
            .param("issuer", issuer)
            .param("subject", subject)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .update() == 1

    override fun hasActiveRole(userId: Long): Boolean =
        jdbcClient
            .sql(
                """
                SELECT EXISTS (
                    SELECT 1
                    FROM user_roles
                    WHERE user_id = :userId AND role = 'admin' AND revoked_at IS NULL
                )
                """.trimIndent(),
            ).param("userId", userId)
            .query(Boolean::class.java)
            .single()
}
