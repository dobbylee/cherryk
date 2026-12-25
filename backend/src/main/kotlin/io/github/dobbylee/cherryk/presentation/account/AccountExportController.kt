package io.github.dobbylee.cherryk.presentation.account

import io.github.dobbylee.cherryk.application.account.ACCOUNT_DATA_SCHEMA_VERSION
import io.github.dobbylee.cherryk.application.account.AccountDataExport
import io.github.dobbylee.cherryk.application.account.AccountDataExportService
import io.github.dobbylee.cherryk.application.account.AccountExportLimitedException
import io.github.dobbylee.cherryk.application.auth.AccountDeletedException
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipal
import io.github.dobbylee.cherryk.platform.web.ApiErrorResponse
import io.github.dobbylee.cherryk.platform.web.apiError
import io.github.dobbylee.cherryk.presentation.auth.AnswersAuthStorageFailures
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.CacheControl
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.core.StreamWriteFeature
import tools.jackson.databind.ObjectMapper

@RestController
@AnswersAuthStorageFailures
class AccountExportController(
    private val exports: AccountDataExportService,
    private val objectMapper: ObjectMapper,
) {
    /** Sends the file while reading it. A failure after the first bytes breaks the connection off. */
    @PostMapping("/api/v1/account/export")
    fun export(
        @AuthenticationPrincipal principal: SignedInPrincipal,
        response: HttpServletResponse,
    ) {
        try {
            exports.export(principal.session) { data ->
                response.contentType = MediaType.APPLICATION_JSON_VALUE
                response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$FILE_NAME\"")
                response.setHeader(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().headerValue)
                // Nginx would otherwise write a large response to a temporary file.
                response.setHeader("X-Accel-Buffering", "no")
                write(data, response)
            }
        } catch (exception: RuntimeException) {
            throw if (response.isCommitted) IncompleteExportException(exception) else exception
        }
    }

    /**
     * Closes the generator only after everything was written, because closing completes open
     * arrays and objects and would turn a truncated file into a valid one.
     */
    private fun write(
        data: AccountDataExport,
        response: HttpServletResponse,
    ) {
        val json =
            objectMapper
                .writer()
                // The response stays open, and uncommitted if it is small, until the export has succeeded.
                .withoutFeatures(StreamWriteFeature.AUTO_CLOSE_TARGET, StreamWriteFeature.FLUSH_PASSED_TO_STREAM)
                .createGenerator(response.outputStream)
        json.writeStartObject()
        json.writeNumberProperty("schemaVersion", ACCOUNT_DATA_SCHEMA_VERSION)
        json.writePOJOProperty("exportedAt", data.exportedAt)
        json.writePOJOProperty("account", data.account)
        data.sections.forEach { (name, records) ->
            json.writeArrayPropertyStart(name)
            records.forEach(json::writePOJO)
            json.writeEndArray()
        }
        json.writeEndObject()
        json.close()
    }

    @ExceptionHandler(AccountDeletedException::class)
    fun accountDeleted(): ResponseEntity<ApiErrorResponse> =
        ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(apiError("unauthorized", "Authentication required."))

    @ExceptionHandler(AccountExportLimitedException::class)
    fun limitReached(exception: AccountExportLimitedException): ResponseEntity<ApiErrorResponse> =
        ResponseEntity
            .status(HttpStatus.TOO_MANY_REQUESTS)
            .header(HttpHeaders.RETRY_AFTER, exception.retryAfterSeconds.toString())
            .body(apiError("rate_limited", exception.message.orEmpty()))

    /**
     * An error body would be appended to the file. Without a handled exception the server
     * closes the connection, so the browser does not keep the incomplete download. This has
     * to be here: AuthStorageFailureHandler comes later and would answer for the cause.
     */
    @ExceptionHandler(IncompleteExportException::class)
    fun breakOff(exception: IncompleteExportException): Nothing = throw exception

    private companion object {
        const val FILE_NAME = "cherryk-data.json"
    }
}

class IncompleteExportException(
    cause: RuntimeException,
) : RuntimeException("The export ended before the file was complete.", cause)
