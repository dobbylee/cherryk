package io.github.dobbylee.cherryk.infrastructure.persistence.auth

import io.github.dobbylee.cherryk.application.auth.AuthEventType
import io.github.dobbylee.cherryk.application.auth.AuthSessionStore
import io.github.dobbylee.cherryk.application.auth.DeviceName
import io.github.dobbylee.cherryk.application.auth.DeviceSession
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.LoginMethod
import io.github.dobbylee.cherryk.application.auth.SessionOwner
import io.github.dobbylee.cherryk.application.auth.StoredRefreshToken
import io.github.dobbylee.cherryk.application.auth.UserRowLock
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

class JdbcAuthSessionStore(
    private val jdbcClient: JdbcClient,
) : AuthSessionStore {
    override fun findOwnerByTokenHash(tokenHash: ByteArray): SessionOwner? =
        jdbcClient
            .sql(
                """
                SELECT session.id, session.user_id
                FROM auth_refresh_tokens token
                JOIN auth_sessions session ON session.id = token.session_id
                WHERE token.token_hash = :tokenHash
                """.trimIndent(),
            ).param("tokenHash", tokenHash)
            .query { resultSet, _ -> resultSet.toSessionOwner() }
            .optional()
            .orElse(null)

    override fun findOwner(sessionId: Long): SessionOwner? =
        jdbcClient
            .sql("SELECT id, user_id FROM auth_sessions WHERE id = :sessionId")
            .param("sessionId", sessionId)
            .query { resultSet, _ -> resultSet.toSessionOwner() }
            .optional()
            .orElse(null)

    override fun findSessions(
        userId: Long,
        now: Instant,
    ): List<DeviceSession> =
        jdbcClient
            .sql(
                """
                SELECT id, device_name, created_at, last_used_at
                FROM auth_sessions
                WHERE user_id = :userId AND expires_at > :now
                ORDER BY last_used_at DESC, id DESC
                """.trimIndent(),
            ).param("userId", userId)
            .param("now", now.toDatabase())
            .query { resultSet, _ ->
                DeviceSession(
                    id = resultSet.getLong("id"),
                    deviceName = resultSet.getString("device_name"),
                    createdAt = resultSet.getInstant("created_at"),
                    lastUsedAt = resultSet.getInstant("last_used_at"),
                )
            }.list()

    override fun lockUser(
        userId: Long,
        lock: UserRowLock,
    ): Boolean {
        val strength =
            when (lock) {
                UserRowLock.EXISTS -> "KEY SHARE"
                UserRowLock.UPDATE -> "NO KEY UPDATE"
                UserRowLock.DELETE -> "UPDATE"
            }
        return jdbcClient
            .sql("SELECT id FROM users WHERE id = :userId FOR $strength")
            .param("userId", userId)
            .query(Long::class.java)
            .optional()
            .isPresent
    }

    override fun lockSession(sessionId: Long): Instant? =
        jdbcClient
            .sql("SELECT expires_at FROM auth_sessions WHERE id = :sessionId FOR UPDATE")
            .param("sessionId", sessionId)
            .query { resultSet, _ -> resultSet.getInstant("expires_at") }
            .optional()
            .orElse(null)

    override fun findToken(tokenHash: ByteArray): StoredRefreshToken? =
        jdbcClient
            .sql(
                """
                SELECT id, generation, token_hash, consumed_at
                FROM auth_refresh_tokens
                WHERE token_hash = :tokenHash
                """.trimIndent(),
            ).param("tokenHash", tokenHash)
            .query { resultSet, _ -> resultSet.toRefreshToken() }
            .optional()
            .orElse(null)

    override fun findActiveToken(sessionId: Long): StoredRefreshToken? =
        jdbcClient
            .sql(
                """
                SELECT id, generation, token_hash, consumed_at
                FROM auth_refresh_tokens
                WHERE session_id = :sessionId AND consumed_at IS NULL
                """.trimIndent(),
            ).param("sessionId", sessionId)
            .query { resultSet, _ -> resultSet.toRefreshToken() }
            .optional()
            .orElse(null)

    override fun createSession(
        userId: Long,
        loginMethod: LoginMethod,
        deviceName: DeviceName,
        now: Instant,
        expiresAt: Instant,
    ): Long =
        jdbcClient
            .sql(
                """
                INSERT INTO auth_sessions (
                    user_id, login_method, device_name, created_at, last_used_at, expires_at
                ) VALUES (
                    :userId, :loginMethod, :deviceName, :now, :now, :expiresAt
                )
                RETURNING id
                """.trimIndent(),
            ).param("userId", userId)
            .param("loginMethod", loginMethod.databaseValue)
            .param("deviceName", deviceName.value)
            .param("now", now.toDatabase())
            .param("expiresAt", expiresAt.toDatabase())
            .query { resultSet, _ -> resultSet.getLong("id") }
            .single()

    override fun extendSession(
        sessionId: Long,
        deviceName: DeviceName,
        now: Instant,
        expiresAt: Instant,
    ) {
        jdbcClient
            .sql(
                """
                UPDATE auth_sessions
                SET last_used_at = :now, expires_at = :expiresAt, device_name = :deviceName
                WHERE id = :sessionId
                """.trimIndent(),
            ).param("sessionId", sessionId)
            .param("deviceName", deviceName.value)
            .param("now", now.toDatabase())
            .param("expiresAt", expiresAt.toDatabase())
            .update()
    }

    override fun deleteSession(sessionId: Long) {
        jdbcClient
            .sql("DELETE FROM auth_sessions WHERE id = :sessionId")
            .param("sessionId", sessionId)
            .update()
    }

    override fun createToken(
        sessionId: Long,
        generation: Int,
        tokenHash: ByteArray,
        now: Instant,
    ) {
        jdbcClient
            .sql(
                """
                INSERT INTO auth_refresh_tokens (session_id, generation, token_hash, issued_at)
                VALUES (:sessionId, :generation, :tokenHash, :now)
                """.trimIndent(),
            ).param("sessionId", sessionId)
            .param("generation", generation)
            .param("tokenHash", tokenHash)
            .param("now", now.toDatabase())
            .update()
    }

    override fun consumeToken(
        tokenId: Long,
        now: Instant,
    ) {
        jdbcClient
            .sql("UPDATE auth_refresh_tokens SET consumed_at = :now WHERE id = :tokenId")
            .param("tokenId", tokenId)
            .param("now", now.toDatabase())
            .update()
    }

    override fun recordUserSeen(
        userId: Long,
        now: Instant,
    ) {
        jdbcClient
            .sql("UPDATE users SET last_seen_at = :now WHERE id = :userId")
            .param("userId", userId)
            .param("now", now.toDatabase())
            .update()
    }

    override fun recordEvent(
        userId: Long,
        sessionId: Long?,
        type: AuthEventType,
        now: Instant,
    ) {
        jdbcClient
            .sql(
                """
                INSERT INTO auth_events (user_id, session_id, event_type, occurred_at)
                VALUES (:userId, :sessionId, :type, :now)
                """.trimIndent(),
            ).param("userId", userId)
            .param("sessionId", sessionId)
            .param("type", type.databaseValue)
            .param("now", now.toDatabase())
            .update()
    }

    override fun findEventTimes(
        userId: Long,
        type: AuthEventType,
        after: Instant,
    ): List<Instant> =
        jdbcClient
            .sql(
                """
                SELECT occurred_at
                FROM auth_events
                WHERE user_id = :userId AND event_type = :type AND occurred_at > :after
                ORDER BY occurred_at
                """.trimIndent(),
            ).param("userId", userId)
            .param("type", type.databaseValue)
            .param("after", after.toDatabase())
            .query { resultSet, _ -> resultSet.getInstant("occurred_at") }
            .list()

    // Spring Session stores the OIDC subject as the principal name.
    override fun deleteSpringSessions(userId: Long) {
        jdbcClient
            .sql(
                """
                DELETE FROM spring_session
                WHERE principal_name IN (
                    SELECT subject
                    FROM user_identities
                    WHERE user_id = :userId AND issuer = :issuer
                )
                """.trimIndent(),
            ).param("userId", userId)
            .param("issuer", GOOGLE_ISSUER)
            .update()
    }

    override fun deleteUser(userId: Long) {
        jdbcClient
            .sql("DELETE FROM users WHERE id = :userId")
            .param("userId", userId)
            .update()
    }

    override fun isUnfinishedAccount(
        userId: Long,
        inactiveSince: Instant,
    ): Boolean =
        jdbcClient
            .sql("$UNFINISHED_ACCOUNTS AND account.id = :userId")
            .param("inactiveSince", inactiveSince.toDatabase())
            .param("userId", userId)
            .query(Long::class.java)
            .optional()
            .isPresent

    override fun findUnfinishedAccounts(
        inactiveSince: Instant,
        limit: Int,
    ): List<Long> =
        jdbcClient
            .sql("$UNFINISHED_ACCOUNTS ORDER BY account.last_seen_at, account.id LIMIT :limit")
            .param("inactiveSince", inactiveSince.toDatabase())
            .param("limit", limit)
            .query { resultSet, _ -> resultSet.getLong("id") }
            .list()

    override fun deleteExpiredSessions(now: Instant): Int = deleteUnlocked("auth_sessions", "expires_at", now)

    override fun deleteTokensConsumedUntil(limit: Instant): Int =
        deleteUnlocked("auth_refresh_tokens", "consumed_at", limit)

    override fun deleteEventsUntil(limit: Instant): Int = deleteUnlocked("auth_events", "occurred_at", limit)

    private fun deleteUnlocked(
        table: String,
        timeColumn: String,
        limit: Instant,
    ): Int =
        jdbcClient
            .sql(
                """
                DELETE FROM $table
                WHERE id IN (
                    SELECT id
                    FROM $table
                    WHERE $timeColumn <= :limit
                    FOR UPDATE SKIP LOCKED
                )
                """.trimIndent(),
            ).param("limit", limit.toDatabase())
            .update()

    private fun ResultSet.toSessionOwner() = SessionOwner(sessionId = getLong("id"), userId = getLong("user_id"))

    private fun ResultSet.toRefreshToken() =
        StoredRefreshToken(
            id = getLong("id"),
            generation = getInt("generation"),
            hash = getBytes("token_hash"),
            consumedAt = getObject("consumed_at", OffsetDateTime::class.java)?.toInstant(),
        )

    private fun ResultSet.getInstant(column: String): Instant =
        getObject(column, OffsetDateTime::class.java).toInstant()

    private fun Instant.toDatabase(): OffsetDateTime = atOffset(ZoneOffset.UTC)

    companion object {
        /**
         * An account with a row in one of these is never deleted automatically. A test
         * requires that every table with user data is either here or part of the account itself.
         */
        val LEARNING_RECORD_TABLES =
            listOf(
                "corrections",
                "quiz_attempts",
                "user_tag_stats",
                "learning_activities",
                "usage_counters",
                "usage_reservations",
            )

        // Creating the account and recording the sign-in are two transactions of one request.
        // The time between them must stay far below a restart of the backend, or an account
        // from just before an update could look like one that was created after it.
        private const val SIGN_UP_SECONDS = 10

        private val UNFINISHED_ACCOUNTS =
            """
            SELECT account.id
            FROM users account
            WHERE account.age_confirmed_at IS NULL
              AND account.last_seen_at <= :inactiveSince
              AND EXISTS (
                  SELECT 1
                  FROM auth_events event
                  WHERE event.user_id = account.id
                    AND event.event_type = 'signed_in'
                    AND event.occurred_at >= account.created_at
                    AND event.occurred_at < account.created_at + interval '$SIGN_UP_SECONDS seconds'
              )
            """.trimIndent() +
                LEARNING_RECORD_TABLES.joinToString("") { table ->
                    "\n  AND NOT EXISTS (SELECT 1 FROM $table WHERE $table.user_id = account.id)"
                }
    }
}
