package io.github.dobbylee.cherryk.infrastructure.security

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.OctetSequenceKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jose.jwk.source.JWKSource
import com.nimbusds.jose.proc.JWSVerificationKeySelector
import com.nimbusds.jose.proc.SecurityContext
import io.github.dobbylee.cherryk.application.auth.AccessTokenIssuer
import io.github.dobbylee.cherryk.application.auth.AccessTokenVerifier
import io.github.dobbylee.cherryk.application.auth.IssuedAccessToken
import io.github.dobbylee.cherryk.application.auth.VerifiedAccessToken
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.JwtAudienceValidator
import org.springframework.security.oauth2.jwt.JwtClaimNames
import org.springframework.security.oauth2.jwt.JwtClaimValidator
import org.springframework.security.oauth2.jwt.JwtClaimsSet
import org.springframework.security.oauth2.jwt.JwtEncoderParameters
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.JwtIssuerValidator
import org.springframework.security.oauth2.jwt.JwtTypeValidator
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit

private const val ISSUER = "https://cherryk.kr"
private const val AUDIENCE = "cherryk-api"
private const val TOKEN_TYPE = "at+jwt"
private const val SESSION_ID_CLAIM = "sid"
private val LIFETIME: Duration = Duration.ofMinutes(15)

class JwtAccessTokenIssuer(
    authKeys: AuthKeys,
    private val clock: Clock,
) : AccessTokenIssuer {
    private val encoder = NimbusJwtEncoder(jwkSource(authKeys))
    private val header =
        JwsHeader
            .with(MacAlgorithm.HS256)
            .type(TOKEN_TYPE)
            .keyId(authKeys.keysFor(AuthKeyPurpose.ACCESS_JWT).first().name)
            .build()

    override fun issue(
        userId: Long,
        sessionId: Long,
    ): IssuedAccessToken {
        val issuedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(ISSUER)
                .audience(listOf(AUDIENCE))
                .subject(userId.toString())
                .claim(SESSION_ID_CLAIM, sessionId.toString())
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plus(LIFETIME))
                .build()
        return IssuedAccessToken(encoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue)
    }
}

class JwtAccessTokenVerifier(
    authKeys: AuthKeys,
    clock: Clock,
) : AccessTokenVerifier {
    private val decoder =
        jwkSource(authKeys).let { source ->
            NimbusJwtDecoder
                .withJwkSource(source)
                // The builder itself only offers asymmetric algorithms.
                .jwtProcessorCustomizer { it.jwsKeySelector = JWSVerificationKeySelector(JWSAlgorithm.HS256, source) }
                .build()
        }.apply {
            // Replaces the defaults, which tolerate 60 seconds of skew and a missing exp.
            setJwtValidator(
                DelegatingOAuth2TokenValidator(
                    JwtTypeValidator(TOKEN_TYPE),
                    JwtIssuerValidator(ISSUER),
                    JwtAudienceValidator(AUDIENCE),
                    // JwtTimestampValidator would still accept the token at the instant of exp.
                    JwtClaimValidator<Instant>(JwtClaimNames.EXP) { clock.instant().isBefore(it) },
                ),
            )
        }

    override fun verify(token: String): VerifiedAccessToken? {
        val jwt =
            try {
                decoder.decode(token)
            } catch (_: JwtException) {
                return null
            }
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

private fun jwkSource(authKeys: AuthKeys): JWKSource<SecurityContext> =
    ImmutableJWKSet(
        JWKSet(
            authKeys.keysFor(AuthKeyPurpose.ACCESS_JWT).map {
                OctetSequenceKey
                    .Builder(it.bytes)
                    .keyID(it.name)
                    .algorithm(JWSAlgorithm.HS256)
                    .build()
            },
        ),
    )
