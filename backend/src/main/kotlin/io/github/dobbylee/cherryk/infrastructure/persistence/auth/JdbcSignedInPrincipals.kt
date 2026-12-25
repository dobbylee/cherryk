package io.github.dobbylee.cherryk.infrastructure.persistence.auth

import io.github.dobbylee.cherryk.application.auth.AuthenticatedUser
import io.github.dobbylee.cherryk.application.auth.LoginMethod
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipal
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipals
import io.github.dobbylee.cherryk.application.auth.VerifiedAccessToken
import io.github.dobbylee.cherryk.domain.user.UserLevel
import org.springframework.jdbc.core.simple.JdbcClient
import java.time.Instant
import java.time.ZoneOffset

class JdbcSignedInPrincipals(
    private val jdbcClient: JdbcClient,
) : SignedInPrincipals {
    override fun find(
        token: VerifiedAccessToken,
        now: Instant,
    ): SignedInPrincipal? =
        jdbcClient
            .sql(
                """
                SELECT account.id, account.display_name, account.level, account.time_zone,
                       account.age_confirmed_at IS NOT NULL AS age_confirmed, session.login_method
                FROM auth_sessions session
                JOIN users account ON account.id = session.user_id
                WHERE session.id = :sessionId
                  AND session.user_id = :userId
                  AND session.expires_at > :now
                """.trimIndent(),
            ).param("sessionId", token.sessionId)
            .param("userId", token.userId)
            .param("now", now.atOffset(ZoneOffset.UTC))
            .query { resultSet, _ ->
                SignedInPrincipal(
                    applicationUser =
                        AuthenticatedUser(
                            id = resultSet.getLong("id"),
                            displayName = resultSet.getString("display_name"),
                            level = UserLevel.fromDatabase(resultSet.getString("level")),
                        ),
                    sessionId = token.sessionId,
                    loginMethod = LoginMethod.fromDatabase(resultSet.getString("login_method")),
                    timeZone = resultSet.getString("time_zone"),
                    ageConfirmed = resultSet.getBoolean("age_confirmed"),
                )
            }.optional()
            .orElse(null)
}
