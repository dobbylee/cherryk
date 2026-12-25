package io.github.dobbylee.cherryk.support

import io.github.dobbylee.cherryk.application.auth.ApplicationUserPrincipal
import io.github.dobbylee.cherryk.application.auth.AuthenticatedUser
import io.github.dobbylee.cherryk.domain.user.UserLevel
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.AuthenticatedPrincipal
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication
import org.springframework.test.web.servlet.request.RequestPostProcessor

/**
 * Signs a request in as an application user without any OIDC claims. The user row is not checked,
 * and admin routes still reject it because they read the Google claims.
 */
fun signedIn(
    userId: Long,
    displayName: String? = "Test learner",
    level: UserLevel = UserLevel.BEGINNER,
): RequestPostProcessor =
    authentication(
        UsernamePasswordAuthenticationToken.authenticated(
            SignedInTestPrincipal(AuthenticatedUser(userId, displayName, level)),
            null,
            emptyList(),
        ),
    )

private class SignedInTestPrincipal(
    override val applicationUser: AuthenticatedUser,
) : ApplicationUserPrincipal,
    AuthenticatedPrincipal {
    override fun getName(): String = applicationUser.id.toString()
}
