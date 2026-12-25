package io.github.dobbylee.cherryk.presentation.auth

import io.github.dobbylee.cherryk.application.auth.UnconfirmedCommitException
import io.github.dobbylee.cherryk.platform.web.ApiErrorResponse
import io.github.dobbylee.cherryk.platform.web.apiError
import org.springframework.dao.DataAccessException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.transaction.TransactionException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice

/** Put on a controller to answer database failures with [AuthStorageFailureHandler]. */
@Target(AnnotationTarget.CLASS)
annotation class AnswersAuthStorageFailures

/**
 * The status tells the browser whether a refresh may have happened: it retries once
 * after any 5xx except 503, soon enough for the server to repeat the same new token.
 */
@RestControllerAdvice(annotations = [AnswersAuthStorageFailures::class])
class AuthStorageFailureHandler {
    /** Nothing was changed. */
    @ExceptionHandler(DataAccessException::class, TransactionException::class)
    fun unavailable(): ResponseEntity<ApiErrorResponse> =
        errorResponse(HttpStatus.SERVICE_UNAVAILABLE, "auth_unavailable")

    /** The change may already be stored. A refresh must be retried, or the learner has to sign in again. */
    @ExceptionHandler(UnconfirmedCommitException::class)
    fun unconfirmed(): ResponseEntity<ApiErrorResponse> = errorResponse(HttpStatus.INTERNAL_SERVER_ERROR, "server_error")

    private fun errorResponse(
        status: HttpStatus,
        code: String,
    ) = ResponseEntity.status(status).body(apiError(code, "Authentication is unavailable."))
}
