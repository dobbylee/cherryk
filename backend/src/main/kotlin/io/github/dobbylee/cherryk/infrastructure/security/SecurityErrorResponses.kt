package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.platform.web.apiError
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.web.servlet.DispatcherServlet
import tools.jackson.databind.ObjectMapper

/** Writes the responses of security filters, which run outside Spring MVC's exception handlers. */
class SecurityErrorResponses(
    private val objectMapper: ObjectMapper,
) {
    fun unauthorized(response: HttpServletResponse) =
        write(response, HttpStatus.UNAUTHORIZED, "unauthorized", "Authentication required.")

    fun forbidden(response: HttpServletResponse) =
        write(response, HttpStatus.FORBIDDEN, "forbidden", "Access is not allowed.")

    fun onboardingRequired(response: HttpServletResponse) =
        write(response, HttpStatus.FORBIDDEN, "onboarding_required", "Finish setting up your account to continue.")

    /** A 401 here would look like a sign-out. The attribute hands [cause] to error reporting. */
    fun unavailable(
        request: HttpServletRequest,
        response: HttpServletResponse,
        cause: Throwable,
    ) {
        request.setAttribute(DispatcherServlet.EXCEPTION_ATTRIBUTE, cause)
        write(response, HttpStatus.SERVICE_UNAVAILABLE, "auth_unavailable", "Authentication is unavailable.")
    }

    private fun write(
        response: HttpServletResponse,
        status: HttpStatus,
        code: String,
        message: String,
    ) {
        response.status = status.value()
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        objectMapper.writeValue(response.outputStream, apiError(code, message))
    }
}
