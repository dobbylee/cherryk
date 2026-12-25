package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.OidcIdentityProfile
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.application.auth.SignInIdentity
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.security.core.AuthenticationException
import org.springframework.security.web.authentication.AuthenticationFailureHandler
import org.springframework.web.filter.OncePerRequestFilter

class LocalAuthenticationFilter(
    private val enabled: Boolean,
    private val identityResolver: OidcIdentityResolver,
    private val deviceSignIn: DeviceSignIn,
    private val failureHandler: AuthenticationFailureHandler,
    private val email: String,
    private val displayName: String,
) : OncePerRequestFilter() {
    override fun shouldNotFilter(request: HttpServletRequest): Boolean =
        request.method != "GET" || request.requestURI != LOCAL_LOGIN_PATH

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        if (!enabled) {
            response.sendError(HttpStatus.NOT_FOUND.value())
            return
        }

        val applicationUser =
            identityResolver.resolveOrCreate(
                OidcIdentityProfile(
                    issuer = GOOGLE_ISSUER,
                    subject = LOCAL_SUBJECT,
                    email = email,
                    emailVerified = true,
                    displayName = displayName,
                    image = null,
                ),
            )
        try {
            // The stored profile looks like a verified Google account, so the identity must not.
            deviceSignIn.complete(request, response, applicationUser.id, SignInIdentity.Local)
        } catch (exception: AuthenticationException) {
            failureHandler.onAuthenticationFailure(request, response, exception)
        }
    }

    companion object {
        const val LOCAL_LOGIN_PATH = "/api/auth/login/local"
        private const val LOCAL_SUBJECT = "cherryk-local-development"
    }
}
