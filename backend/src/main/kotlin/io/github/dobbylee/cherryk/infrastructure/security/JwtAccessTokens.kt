package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.application.auth.AccessTokenIssuer
import io.github.dobbylee.cherryk.application.auth.AccessTokenVerifier
import io.github.dobbylee.cherryk.application.auth.IssuedAccessToken
import io.github.dobbylee.cherryk.application.auth.VerifiedAccessToken
import org.springframework.security.oauth2.jwt.JwtClaimNames
import java.time.Clock
import java.time.Duration

private const val SESSION_ID_CLAIM = "sid"
private val LIFETIME: Duration = Duration.ofMinutes(15)

class JwtAccessTokenIssuer(
    authKeys: AuthKeys,
    clock: Clock,
) : AccessTokenIssuer {
    private val jwts = accessJwts(authKeys, clock)

    override fun issue(
        userId: Long,
        sessionId: Long,
    ) = IssuedAccessToken(
        jwts.encode(LIFETIME) {
            subject(userId.toString())
            claim(SESSION_ID_CLAIM, sessionId.toString())
        },
    )
}

class JwtAccessTokenVerifier(
    authKeys: AuthKeys,
    clock: Clock,
) : AccessTokenVerifier {
    private val jwts = accessJwts(authKeys, clock)

    override fun verify(token: String): VerifiedAccessToken? {
        val jwt = jwts.decode(token) ?: return null
        return VerifiedAccessToken(
            userId = databaseId(jwt.claims[JwtClaimNames.SUB]) ?: return null,
            sessionId = databaseId(jwt.claims[SESSION_ID_CLAIM]) ?: return null,
        )
    }

    private fun databaseId(claim: Any?): Long? = (claim as? String)?.takeIf(DATABASE_ID::matches)?.toLongOrNull()

    private companion object {
        val DATABASE_ID = Regex("[1-9][0-9]*")
    }
}

private fun accessJwts(
    authKeys: AuthKeys,
    clock: Clock,
) = PurposeJwts(
    authKeys = authKeys,
    purpose = AuthKeyPurpose.ACCESS_JWT,
    type = "at+jwt",
    issuer = "https://cherryk.kr",
    audience = "cherryk-api",
    clock = clock,
)
