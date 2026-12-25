package io.github.dobbylee.cherryk.presentation.auth

import io.github.dobbylee.cherryk.application.auth.ApplicationUserPrincipal
import io.github.dobbylee.cherryk.application.auth.AuthenticatedUser
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.github.dobbylee.cherryk.infrastructure.security.ProvisionedOidcUser
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.core.oidc.OidcIdToken
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class CurrentUserResolverTest {
    private val resolver = CurrentUserResolver()

    @Test
    fun `accepts only principals that carry an application user`() {
        val applicationUser = authenticatedUser()
        val principal = ProvisionedOidcUser(applicationUser, oidcUser())

        assertEquals(applicationUser, resolver.resolve(principal))
        assertNull(resolver.resolve(oidcUser()))
    }

    @Test
    fun `keeps the provisioned application user across session serialization`() {
        val principal = ProvisionedOidcUser(authenticatedUser(), oidcUser())

        val restored =
            ByteArrayOutputStream().use { bytes ->
                ObjectOutputStream(bytes).use { it.writeObject(principal) }
                ObjectInputStream(ByteArrayInputStream(bytes.toByteArray())).use { it.readObject() }
            }

        val applicationPrincipal = assertIs<ApplicationUserPrincipal>(restored)
        assertEquals(authenticatedUser(), applicationPrincipal.applicationUser)
    }

    private fun authenticatedUser() =
        AuthenticatedUser(
            id = 42L,
            displayName = "Cherry",
            level = UserLevel.BEGINNER,
        )

    private fun oidcUser() =
        DefaultOidcUser(
            emptyList(),
            OidcIdToken.withTokenValue("test-token")
                .issuedAt(Instant.parse("2026-01-01T00:00:00Z"))
                .expiresAt(Instant.parse("2026-01-01T01:00:00Z"))
                .issuer(GOOGLE_ISSUER)
                .subject(TEST_SUBJECT)
                .build(),
        )
}

private const val TEST_SUBJECT = "google-subject"
