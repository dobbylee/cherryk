package io.github.dobbylee.cherryk.presentation.account

import io.github.dobbylee.cherryk.application.auth.AccountDeletionService
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipal
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import io.github.dobbylee.cherryk.platform.web.endServletSession
import io.github.dobbylee.cherryk.presentation.auth.AnswersAuthStorageFailures
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode

@RestController
@AnswersAuthStorageFailures
class AccountDeletionController(
    private val deletion: AccountDeletionService,
    private val authCookies: AuthCookies,
) {
    /**
     * Also serves learners who say they are under 14, before the age confirmation. Such a
     * reason is neither expected in the request nor recorded.
     *
     * A 500 means that the account may or may not be deleted, so it leaves the cookies
     * alone: the next request then shows which of the two happened.
     */
    @PostMapping("/api/v1/account/deletion")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun delete(
        @AuthenticationPrincipal principal: SignedInPrincipal,
        @RequestBody payload: JsonNode,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ) {
        val shownUserId = payload.textValue("userId")
        if (payload.textValue("confirmation") != CONFIRMATION || shownUserId?.matches(USER_ID) != true) {
            throw AccountInvalidRequestException("The account deletion was not confirmed.")
        }
        // Tabs share cookies: another tab may have signed in with an account this one does not show.
        val userId = principal.applicationUser.id
        if (shownUserId != userId.toString()) {
            throw AccountChangedException("Nothing was deleted.")
        }
        if (!deletion.delete(userId)) {
            throw AccountAuthenticationException()
        }
        request.endServletSession()
        authCookies.clearSignedIn(response)
    }

    private fun JsonNode.textValue(fieldName: String): String? = get(fieldName)?.takeIf(JsonNode::isString)?.stringValue()

    private companion object {
        const val CONFIRMATION = "DELETE"
        val USER_ID = Regex("[1-9]\\d*")
    }
}
