package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.application.auth.AccessTokenIssuer
import io.github.dobbylee.cherryk.application.auth.AuthSessionService
import io.github.dobbylee.cherryk.application.auth.DeviceName
import io.github.dobbylee.cherryk.application.auth.RefreshToken
import io.github.dobbylee.cherryk.application.auth.SignInIdentity
import io.github.dobbylee.cherryk.application.auth.SignInResult
import io.github.dobbylee.cherryk.infrastructure.metrics.AuthMetrics
import io.github.dobbylee.cherryk.infrastructure.metrics.SignInOutcome
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import io.github.dobbylee.cherryk.platform.web.endServletSession
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.slf4j.LoggerFactory
import org.springframework.http.HttpHeaders
import org.springframework.security.authentication.AuthenticationServiceException
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.core.Authentication
import org.springframework.security.web.DefaultRedirectStrategy
import org.springframework.security.web.authentication.AuthenticationSuccessHandler

/** Ends a verified login: stores the device session, then hands the browser its cookies. */
class DeviceSignIn(
    private val sessions: AuthSessionService,
    private val accessTokens: AccessTokenIssuer,
    private val authCookies: AuthCookies,
    private val metrics: AuthMetrics,
) {
    private val redirectStrategy = DefaultRedirectStrategy()

    /** Throws an `AuthenticationException`, without setting any cookie, when the sign-in was not stored. */
    fun complete(
        request: HttpServletRequest,
        response: HttpServletResponse,
        userId: Long,
        identity: SignInIdentity,
    ) {
        val result =
            try {
                sessions.signIn(
                    userId = userId,
                    identity = identity,
                    deviceName = DeviceName.fromUserAgent(request.getHeader(HttpHeaders.USER_AGENT)),
                    presentedToken = AuthCookies.refreshToken(request)?.let(RefreshToken::parse),
                )
            } catch (exception: RuntimeException) {
                throw AuthenticationServiceException("The sign-in could not be stored.", exception)
            }
        val signedIn =
            result as? SignInResult.SignedIn
                ?: throw BadCredentialsException("The account was deleted during the sign-in.")

        endOldSession(request)
        authCookies.addSignedIn(
            response,
            accessToken = accessTokens.issue(signedIn.session.userId, signedIn.session.sessionId).value,
            refreshToken = signedIn.refreshToken.encode(),
        )
        metrics.record(SignInOutcome.SUCCEEDED)
        redirectStrategy.sendRedirect(request, response, "/")
    }

    /**
     * Ends a session from before the token sign-in. Nothing accepts such a session any
     * more, so a failure must not undo the sign-in that is already stored.
     */
    private fun endOldSession(request: HttpServletRequest) {
        try {
            request.endServletSession()
        } catch (exception: RuntimeException) {
            logger.warn("An old session could not be ended ({}).", exception.javaClass.simpleName)
        }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(DeviceSignIn::class.java)
    }
}

/** Continues after Spring Security has verified a Google login. */
class OidcLoginSuccessHandler(
    private val deviceSignIn: DeviceSignIn,
) : AuthenticationSuccessHandler {
    override fun onAuthenticationSuccess(
        request: HttpServletRequest,
        response: HttpServletResponse,
        authentication: Authentication,
    ) {
        val user = authentication.principal as ProvisionedOidcUser
        // user.claims also holds the unsigned user info response, which must not earn a role.
        val claims = user.idToken.claims
        deviceSignIn.complete(
            request,
            response,
            userId = user.applicationUser.id,
            identity =
                SignInIdentity.Google(
                    issuer = claims["iss"]?.toString().orEmpty(),
                    subject = claims["sub"]?.toString().orEmpty(),
                    email = claims["email"] as? String,
                    emailVerified = claims["email_verified"] == true,
                ),
        )
    }
}
