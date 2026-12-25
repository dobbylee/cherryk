package io.github.dobbylee.cherryk.presentation.auth

import io.github.dobbylee.cherryk.application.auth.SignedInPrincipal
import io.github.dobbylee.cherryk.presentation.account.AccountUserResponse
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    @GetMapping("/me")
    fun me(
        @AuthenticationPrincipal principal: SignedInPrincipal?,
        csrfToken: CsrfToken,
    ): MeResponse {
        check(csrfToken.token.isNotEmpty())
        return MeResponse(user = principal?.let(AccountUserResponse::from))
    }
}

data class MeResponse(
    val user: AccountUserResponse?,
)
