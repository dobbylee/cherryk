package io.github.dobbylee.cherryk.infrastructure.security

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.jwk.JWKSet
import com.nimbusds.jose.jwk.OctetSequenceKey
import com.nimbusds.jose.jwk.source.ImmutableJWKSet
import com.nimbusds.jose.proc.JWSVerificationKeySelector
import com.nimbusds.jose.proc.SecurityContext
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator
import org.springframework.security.oauth2.jose.jws.MacAlgorithm
import org.springframework.security.oauth2.jwt.JwsHeader
import org.springframework.security.oauth2.jwt.Jwt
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

/** Signs and checks the JWTs of one purpose. Key, type, issuer, and audience must all match. */
internal class PurposeJwts(
    authKeys: AuthKeys,
    purpose: AuthKeyPurpose,
    type: String,
    private val issuer: String,
    private val audience: String,
    private val clock: Clock,
) {
    private val keys = authKeys.keysFor(purpose)
    private val jwkSource =
        ImmutableJWKSet<SecurityContext>(
            JWKSet(
                keys.map {
                    OctetSequenceKey
                        .Builder(it.bytes)
                        .keyID(it.name)
                        .algorithm(JWSAlgorithm.HS256)
                        .build()
                },
            ),
        )
    private val header =
        JwsHeader
            .with(MacAlgorithm.HS256)
            .type(type)
            .keyId(keys.first().name)
            .build()
    private val encoder = NimbusJwtEncoder(jwkSource)
    private val decoder =
        NimbusJwtDecoder
            .withJwkSource(jwkSource)
            // The builder itself only offers asymmetric algorithms.
            .jwtProcessorCustomizer { it.jwsKeySelector = JWSVerificationKeySelector(JWSAlgorithm.HS256, jwkSource) }
            .build()
            .apply {
                // Replaces the defaults, which tolerate 60 seconds of skew and a missing exp.
                setJwtValidator(
                    DelegatingOAuth2TokenValidator(
                        JwtTypeValidator(type),
                        JwtIssuerValidator(issuer),
                        JwtAudienceValidator(audience),
                        // JwtTimestampValidator would still accept the token at the instant of exp.
                        JwtClaimValidator<Instant>(JwtClaimNames.EXP) { clock.instant().isBefore(it) },
                    ),
                )
            }

    fun encode(
        lifetime: Duration,
        addClaims: JwtClaimsSet.Builder.() -> Unit,
    ): String {
        val issuedAt = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val claims =
            JwtClaimsSet
                .builder()
                .issuer(issuer)
                .audience(listOf(audience))
                .issuedAt(issuedAt)
                .expiresAt(issuedAt.plus(lifetime))
                .apply(addClaims)
                .build()
        return encoder.encode(JwtEncoderParameters.from(header, claims)).tokenValue
    }

    fun decode(token: String): Jwt? =
        try {
            decoder.decode(token)
        } catch (_: JwtException) {
            null
        }
}
