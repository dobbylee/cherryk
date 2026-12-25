package io.github.dobbylee.cherryk.presentation.auth

import io.github.dobbylee.cherryk.application.auth.ApplicationUserPrincipal
import io.github.dobbylee.cherryk.application.auth.AuthenticatedUser
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import org.springframework.security.core.AuthenticatedPrincipal
import org.springframework.security.oauth2.core.oidc.user.OidcUser
import org.springframework.stereotype.Component

@Component
class CurrentUserResolver(
    private val identityResolver: OidcIdentityResolver,
) {
    /** Controllers must not widen this type to `Any`: anonymous requests carry a String principal. */
    fun resolve(principal: AuthenticatedPrincipal?): AuthenticatedUser? =
        when (principal) {
            is ApplicationUserPrincipal -> principal.applicationUser
            // Sessions created before 2026-07-31 may still hold a plain OidcUser.
            // Remove with the token authentication switch (C1), which ends every session.
            is OidcUser ->
                identityResolver.findExisting(
                    issuer = principal.claims["iss"]?.toString().orEmpty(),
                    subject = principal.claims["sub"]?.toString().orEmpty(),
                )
            else -> null
        }
}
