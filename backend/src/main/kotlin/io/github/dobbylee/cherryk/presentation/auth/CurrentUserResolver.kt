package io.github.dobbylee.cherryk.presentation.auth

import io.github.dobbylee.cherryk.application.auth.ApplicationUserPrincipal
import io.github.dobbylee.cherryk.application.auth.AuthenticatedUser
import org.springframework.security.core.AuthenticatedPrincipal
import org.springframework.stereotype.Component

@Component
class CurrentUserResolver {
    /** Controllers must not widen this type to `Any`: anonymous requests carry a String principal. */
    fun resolve(principal: AuthenticatedPrincipal?): AuthenticatedUser? =
        (principal as? ApplicationUserPrincipal)?.applicationUser
}
