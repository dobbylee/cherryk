package io.github.dobbylee.cherryk.presentation.correction

import io.github.dobbylee.cherryk.application.auth.AccountDeletedException
import io.github.dobbylee.cherryk.application.correction.CorrectionOutputException
import io.github.dobbylee.cherryk.application.usage.UsageCapacityReachedException
import io.github.dobbylee.cherryk.application.usage.UsageLimitExceededException
import io.github.dobbylee.cherryk.application.usage.UsageRateLimitedException
import io.github.dobbylee.cherryk.platform.web.ApiErrorResponse
import io.github.dobbylee.cherryk.platform.web.apiError
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.web.HttpMediaTypeNotSupportedException
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

@RestControllerAdvice(assignableTypes = [CorrectionController::class, CorrectionHistoryController::class])
class CorrectionExceptionHandler {
    @ExceptionHandler(CorrectionAuthenticationException::class, AccountDeletedException::class)
    fun authenticationRequired(): ResponseEntity<ApiErrorResponse> =
        errorResponse(
            HttpStatus.UNAUTHORIZED,
            "unauthorized",
            "Authentication required.",
        )

    @ExceptionHandler(
        HttpMessageNotReadableException::class,
        HttpMediaTypeNotSupportedException::class,
    )
    fun requestBodyMustBeJson(): ResponseEntity<ApiErrorResponse> =
        errorResponse(
            HttpStatus.BAD_REQUEST,
            "invalid_request",
            "Request body must be JSON.",
        )

    @ExceptionHandler(CorrectionInvalidRequestException::class)
    fun invalidRequest(): ResponseEntity<ApiErrorResponse> =
        errorResponse(
            HttpStatus.BAD_REQUEST,
            "invalid_request",
            "Correction request is invalid.",
        )

    @ExceptionHandler(CorrectionNotFoundException::class)
    fun notFound(): ResponseEntity<ApiErrorResponse> =
        errorResponse(
            HttpStatus.NOT_FOUND,
            "correction_not_found",
            "Correction was not found.",
        )

    @ExceptionHandler(CorrectionAuthenticationUnavailableException::class)
    fun authenticationUnavailable(): ResponseEntity<ApiErrorResponse> =
        errorResponse(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "server_error",
            "Authentication is unavailable.",
        )

    @ExceptionHandler(CorrectionOutputException::class)
    fun invalidOutput(
        exception: CorrectionOutputException,
    ): ResponseEntity<ApiErrorResponse> =
        errorResponse(
            HttpStatus.BAD_GATEWAY,
            exception.code,
            exception.message.orEmpty(),
        )

    @ExceptionHandler(UsageLimitExceededException::class)
    fun usageLimitExceeded(
        exception: UsageLimitExceededException,
    ): ResponseEntity<ApiErrorResponse> =
        errorResponse(
            HttpStatus.TOO_MANY_REQUESTS,
            exception.code,
            exception.message.orEmpty(),
        )

    @ExceptionHandler(UsageRateLimitedException::class)
    fun usageRateLimited(
        exception: UsageRateLimitedException,
    ): ResponseEntity<ApiErrorResponse> =
        ResponseEntity
            .status(HttpStatus.TOO_MANY_REQUESTS)
            .header(HttpHeaders.RETRY_AFTER, exception.retryAfterSeconds.toString())
            .body(apiError(exception.code, exception.message.orEmpty()))

    @ExceptionHandler(UsageCapacityReachedException::class)
    fun usageCapacityReached(
        exception: UsageCapacityReachedException,
    ): ResponseEntity<ApiErrorResponse> =
        ResponseEntity
            .status(HttpStatus.SERVICE_UNAVAILABLE)
            .header(HttpHeaders.RETRY_AFTER, exception.retryAfterSeconds.toString())
            .body(apiError(exception.code, exception.message.orEmpty()))

    @ExceptionHandler(CorrectionUnavailableException::class)
    fun unavailable(): ResponseEntity<ApiErrorResponse> =
        errorResponse(
            HttpStatus.INTERNAL_SERVER_ERROR,
            "server_error",
            "Correction is unavailable.",
        )

    private fun errorResponse(
        status: HttpStatus,
        code: String,
        message: String,
    ) = ResponseEntity.status(status).body(apiError(code, message))
}
