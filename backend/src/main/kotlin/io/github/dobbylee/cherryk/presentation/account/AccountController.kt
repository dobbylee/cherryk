package io.github.dobbylee.cherryk.presentation.account

import io.github.dobbylee.cherryk.application.account.AccountProfile
import io.github.dobbylee.cherryk.application.account.AccountProfileService
import io.github.dobbylee.cherryk.application.auth.AuthSessionService
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipal
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import io.github.dobbylee.cherryk.presentation.auth.AnswersAuthStorageFailures
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode

/** The settings and signed-in devices of the learner who sends the request. */
@RestController
@AnswersAuthStorageFailures
@RequestMapping("/api/v1/account")
class AccountController(
    private val profiles: AccountProfileService,
    private val sessions: AuthSessionService,
    private val authCookies: AuthCookies,
) {
    @GetMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
    fun account(
        @AuthenticationPrincipal principal: SignedInPrincipal?,
    ): AccountResponse = AccountResponse.from(profiles.find(signedIn(principal).applicationUser.id).orSignedOut())

    @PatchMapping(produces = [MediaType.APPLICATION_JSON_VALUE])
    fun update(
        @AuthenticationPrincipal principal: SignedInPrincipal?,
        @RequestBody payload: JsonNode,
    ): AccountResponse {
        val userId = signedIn(principal).applicationUser.id
        val request =
            AccountUpdateRequest.fromJson(payload)
                ?: throw AccountInvalidRequestException("Account update request is invalid.")
        // As in onboarding: later activity would be saved with the wrong account's time zone.
        if (request.userId != null && request.userId != userId.toString()) {
            throw AccountChangedException("Nothing was saved.")
        }
        return AccountResponse.from(profiles.update(userId, request.level, request.timeZone).orSignedOut())
    }

    /**
     * Open before the age confirmation. Repeating it keeps the first confirmation time.
     *
     * Tabs share cookies: another tab may have signed in with an account that the page does
     * not show. The age confirmation cannot be undone, so it must not reach that account.
     */
    @PostMapping("/onboarding", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun completeOnboarding(
        @AuthenticationPrincipal principal: SignedInPrincipal?,
        @RequestBody payload: JsonNode,
    ): OnboardingResponse {
        val userId = signedIn(principal).applicationUser.id
        val request =
            OnboardingRequest.fromJson(payload)
                ?: throw AccountInvalidRequestException("Onboarding request is invalid.")
        if (request.userId != userId.toString()) {
            throw AccountChangedException("Nothing was saved.")
        }
        val profile = profiles.completeOnboarding(userId, request.level, request.timeZone).orSignedOut()
        return OnboardingResponse(AccountUserResponse.from(profile))
    }

    @GetMapping("/sessions", produces = [MediaType.APPLICATION_JSON_VALUE])
    fun sessions(
        @AuthenticationPrincipal principal: SignedInPrincipal?,
    ): AccountSessionsResponse {
        val current = signedIn(principal).session
        return AccountSessionsResponse.from(sessions.list(current.userId), current.sessionId)
    }

    /** An unusable id gets the same answer as the id of another learner's session. */
    @DeleteMapping("/sessions/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun revokeSession(
        @AuthenticationPrincipal principal: SignedInPrincipal?,
        @PathVariable id: String,
        response: HttpServletResponse,
    ) {
        val current = signedIn(principal).session
        val sessionId = id.takeIf(SESSION_ID::matches)?.toLongOrNull() ?: throw AccountSessionNotFoundException()
        if (!sessions.revoke(current.userId, sessionId)) {
            throw AccountSessionNotFoundException()
        }
        if (sessionId == current.sessionId) {
            authCookies.clearSignedIn(response)
        }
    }

    private fun signedIn(principal: SignedInPrincipal?): SignedInPrincipal =
        principal ?: throw AccountAuthenticationException()

    /** The account was deleted after this request was authenticated. */
    private fun AccountProfile?.orSignedOut(): AccountProfile = this ?: throw AccountAuthenticationException()

    private companion object {
        val SESSION_ID = Regex("[1-9][0-9]*")
    }
}

class AccountAuthenticationException : RuntimeException("Authentication required.")

class AccountInvalidRequestException(
    message: String,
) : RuntimeException(message)

/** [outcome] tells what happened to the request. */
class AccountChangedException(
    outcome: String,
) : RuntimeException("You are now signed in with a different account. $outcome")

class AccountSessionNotFoundException : RuntimeException("Device session was not found.")
