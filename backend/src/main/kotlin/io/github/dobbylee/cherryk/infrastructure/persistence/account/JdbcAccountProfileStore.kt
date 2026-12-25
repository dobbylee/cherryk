package io.github.dobbylee.cherryk.infrastructure.persistence.account

import io.github.dobbylee.cherryk.application.account.AccountProfile
import io.github.dobbylee.cherryk.application.account.AccountProfileStore
import io.github.dobbylee.cherryk.domain.user.UserLevel
import org.springframework.jdbc.core.simple.JdbcClient
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

class JdbcAccountProfileStore(
    private val jdbcClient: JdbcClient,
) : AccountProfileStore {
    override fun find(userId: Long): AccountProfile? =
        jdbcClient
            .sql(
                """
                SELECT id, display_name, email, image, level, time_zone, age_confirmed_at, created_at
                FROM users
                WHERE id = :userId
                """.trimIndent(),
            ).param("userId", userId)
            .query { resultSet, _ -> resultSet.toAccountProfile() }
            .optional()
            .orElse(null)

    override fun supportsTimeZone(timeZone: String): Boolean =
        jdbcClient
            .sql("SELECT EXISTS (SELECT 1 FROM pg_timezone_names WHERE name = :timeZone)")
            .param("timeZone", timeZone)
            .query(Boolean::class.java)
            .single()

    override fun changeTimeZone(
        userId: Long,
        timeZone: String,
        now: Instant,
    ) = update("time_zone = :value", userId, timeZone, now)

    override fun changeLevel(
        userId: Long,
        level: UserLevel,
        now: Instant,
    ) = update("level = :value", userId, level.databaseValue, now)

    override fun confirmAge(
        userId: Long,
        now: Instant,
    ) = update("age_confirmed_at = COALESCE(age_confirmed_at, :value)", userId, now.toDatabase(), now)

    private fun update(
        assignment: String,
        userId: Long,
        value: Any,
        now: Instant,
    ) {
        jdbcClient
            .sql("UPDATE users SET $assignment, updated_at = :now WHERE id = :userId")
            .param("value", value)
            .param("now", now.toDatabase())
            .param("userId", userId)
            .update()
    }

    private fun ResultSet.toAccountProfile() =
        AccountProfile(
            userId = getLong("id"),
            displayName = getString("display_name"),
            email = getString("email"),
            image = getString("image"),
            level = UserLevel.fromDatabase(getString("level")),
            timeZone = getString("time_zone"),
            ageConfirmedAt = getObject("age_confirmed_at", OffsetDateTime::class.java)?.toInstant(),
            createdAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
        )

    private fun Instant.toDatabase(): OffsetDateTime = atOffset(ZoneOffset.UTC)
}
