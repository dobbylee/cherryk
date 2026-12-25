package io.github.dobbylee.cherryk.presentation.account

import io.github.dobbylee.cherryk.application.account.InvalidAccountTimeZone
import io.github.dobbylee.cherryk.platform.web.ApiErrorResponse
import io.github.dobbylee.cherryk.platform.web.apiError
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

@RestControllerAdvice(assignableTypes = [AccountController::class, AccountDeletionController::class])
class AccountExceptionHandler {
    @ExceptionHandler(AccountAuthenticationException::class)
    fun authenticationRequired(): ResponseEntity<ApiErrorResponse> =
        errorResponse(HttpStatus.UNAUTHORIZED, "unauthorized", "Authentication required.")

    @ExceptionHandler(
        HttpMessageNotReadableException::class,
        HttpMediaTypeNotSupportedException::class,
    )
    fun requestBodyMustBeJson(): ResponseEntity<ApiErrorResponse> =
        errorResponse(HttpStatus.BAD_REQUEST, "invalid_request", "Request body must be JSON.")

    @ExceptionHandler(AccountInvalidRequestException::class, InvalidAccountTimeZone::class)
    fun invalidRequest(exception: RuntimeException): ResponseEntity<ApiErrorResponse> =
        errorResponse(HttpStatus.BAD_REQUEST, "invalid_request", exception.message.orEmpty())

    @ExceptionHandler(AccountChangedException::class)
    fun accountChanged(exception: AccountChangedException): ResponseEntity<ApiErrorResponse> =
        errorResponse(HttpStatus.CONFLICT, "account_changed", exception.message.orEmpty())

    @ExceptionHandler(AccountSessionNotFoundException::class)
    fun sessionNotFound(): ResponseEntity<ApiErrorResponse> =
        errorResponse(HttpStatus.NOT_FOUND, "session_not_found", "Device session was not found.")

    private fun errorResponse(
        status: HttpStatus,
        code: String,
        message: String,
    ) = ResponseEntity.status(status).body(apiError(code, message))
}
