package io.github.dobbylee.cherryk.presentation.auth

import io.github.dobbylee.cherryk.application.auth.AccessTokenIssuer
import io.github.dobbylee.cherryk.application.auth.AccessTokenVerifier
import io.github.dobbylee.cherryk.application.auth.AuthSessionService
import io.github.dobbylee.cherryk.application.auth.DeviceName
import io.github.dobbylee.cherryk.application.auth.RefreshOutcome
import io.github.dobbylee.cherryk.application.auth.RefreshOutcomes
import io.github.dobbylee.cherryk.application.auth.RefreshResult
import io.github.dobbylee.cherryk.application.auth.RefreshToken
import io.github.dobbylee.cherryk.application.auth.SessionOwner
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipal
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import io.github.dobbylee.cherryk.platform.web.apiError
import io.github.dobbylee.cherryk.platform.web.endServletSession
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Refreshes and ends the device session of a browser. Cookies do not authenticate
 * requests below `/api/auth`, so a principal here always comes from a Bearer token.
 */
@RestController
@AnswersAuthStorageFailures
@RequestMapping("/api/auth")
class SessionController(
    private val sessions: AuthSessionService,
    private val accessTokenIssuer: AccessTokenIssuer,
    private val accessTokenVerifier: AccessTokenVerifier,
    private val authCookies: AuthCookies,
    private val outcomes: RefreshOutcomes,
) {
    @PostMapping("/refresh")
    fun refresh(
        @AuthenticationPrincipal bearer: SignedInPrincipal?,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): ResponseEntity<Any> {
        if (bearer != null) {
            return unauthorized()
        }
        // A malformed token is unknown without asking the database.
        val presented = AuthCookies.refreshToken(request)?.let(RefreshToken::parse)
        val result =
            presented?.let { sessions.refresh(it, DeviceName.fromUserAgent(request.getHeader(HttpHeaders.USER_AGENT))) }
                ?: RefreshResult.Unknown

        val answer =
            when (result) {
                is RefreshResult.Rotated -> renewed(response, result.session, result.refreshToken)
                is RefreshResult.Repeated -> renewed(response, result.session, result.refreshToken)
                RefreshResult.Unknown, RefreshResult.Expired -> {
                    authCookies.clearSignedIn(response)
                    unauthorized()
                }
                RefreshResult.Reused -> {
                    authCookies.clearSignedIn(response)
                    error(HttpStatus.UNAUTHORIZED, "session_revoked", "For your security, please sign in again.")
                }
                RefreshResult.Unavailable ->
                    error(HttpStatus.SERVICE_UNAVAILABLE, "auth_unavailable", "Authentication is unavailable.")
            }
        outcomes.record(result.outcome())
        return answer
    }

    /** Succeeds even when no session is left to end, so a browser can always clear its cookies. */
    @PostMapping("/logout")
    fun logout(
        @AuthenticationPrincipal bearer: SignedInPrincipal?,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): ResponseEntity<Any> {
        if (bearer != null) {
            sessions.signOut(refreshToken = null, accessSession = bearer.session)
        } else {
            sessions.signOut(
                refreshToken = AuthCookies.refreshToken(request)?.let(RefreshToken::parse),
                accessSession =
                    AuthCookies
                        .accessToken(request)
                        ?.let(accessTokenVerifier::verify)
                        ?.let { SessionOwner(sessionId = it.sessionId, userId = it.userId) },
            )
        }
        request.endServletSession()
        authCookies.clearSignedIn(response)
        return ResponseEntity.noContent().build()
    }

    private fun renewed(
        response: HttpServletResponse,
        session: SessionOwner,
        refreshToken: RefreshToken,
    ): ResponseEntity<Any> {
        val accessToken = accessTokenIssuer.issue(session.userId, session.sessionId)
        authCookies.addSignedIn(response, accessToken.value, refreshToken.encode())
        return ResponseEntity.noContent().build()
    }

    private fun unauthorized() = error(HttpStatus.UNAUTHORIZED, "unauthorized", "Authentication required.")

    private fun error(
        status: HttpStatus,
        code: String,
        message: String,
    ): ResponseEntity<Any> = ResponseEntity.status(status).body(apiError(code, message))

    private fun RefreshResult.outcome(): RefreshOutcome =
        when (this) {
            is RefreshResult.Rotated -> RefreshOutcome.ROTATED
            is RefreshResult.Repeated -> RefreshOutcome.REPEATED
            RefreshResult.Unknown -> RefreshOutcome.UNKNOWN
            RefreshResult.Expired -> RefreshOutcome.EXPIRED
            RefreshResult.Reused -> RefreshOutcome.REUSED
            RefreshResult.Unavailable -> RefreshOutcome.UNAVAILABLE
        }
}
