package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.application.auth.AdminRoleStore
import io.github.dobbylee.cherryk.application.auth.LoginMethod
import io.github.dobbylee.cherryk.application.auth.SessionPrincipal
import org.springframework.dao.DataAccessException
import org.springframework.security.authorization.AuthorizationDecision
import org.springframework.security.authorization.AuthorizationManager
import org.springframework.security.authorization.AuthorizationResult
import org.springframework.security.core.Authentication
import org.springframework.security.web.access.intercept.RequestAuthorizationContext
import java.util.function.Supplier

/**
 * The admin role could not be read. The switch to token authentication (C1) maps this
 * to a 503. Without that mapping it leaves the security filters and is reported as an
 * unhandled 500, and access is still not allowed. It is deliberately not an
 * `AccessDeniedException`, which would hide the failure as a 403.
 */
class AdminRoleUnavailableException(
    cause: DataAccessException,
) : RuntimeException("The admin role could not be checked.", cause)

/**
 * Reads the admin role from the database on every request, so a revocation applies
 * to the next one. A local sign-in is an admin only while local login is available
 * and never uses a stored role.
 */
class AdminRoleAuthorizationManager(
    private val roles: AdminRoleStore,
    localLoginEnabled: Boolean,
    secureCookies: Boolean,
) : AuthorizationManager<RequestAuthorizationContext> {
    private val localAdminAllowed = localLoginEnabled && !secureCookies

    override fun authorize(
        authentication: Supplier<out Authentication>,
        context: RequestAuthorizationContext,
    ): AuthorizationResult {
        val resolved = authentication.get()
        val principal = resolved.principal as? SessionPrincipal
        return AuthorizationDecision(resolved.isAuthenticated && principal != null && isAdmin(principal))
    }

    private fun isAdmin(principal: SessionPrincipal): Boolean =
        when (principal.loginMethod) {
            LoginMethod.LOCAL -> localAdminAllowed
            LoginMethod.GOOGLE ->
                try {
                    roles.hasActiveRole(principal.applicationUser.id)
                } catch (exception: DataAccessException) {
                    throw AdminRoleUnavailableException(exception)
                }
        }
}
