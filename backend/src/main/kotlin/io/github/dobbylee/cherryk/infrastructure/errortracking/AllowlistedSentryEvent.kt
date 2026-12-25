package io.github.dobbylee.cherryk.infrastructure.errortracking

import io.github.dobbylee.cherryk.application.correction.CorrectionOutputException
import io.github.dobbylee.cherryk.application.correction.CorrectionProviderException
import io.github.dobbylee.cherryk.application.ocr.OcrProviderException
import io.github.dobbylee.cherryk.application.quiz.AdminQuizApplicationException
import io.github.dobbylee.cherryk.application.quiz.QuizDraftProviderException
import io.github.dobbylee.cherryk.application.usage.UsageCapacityReachedException
import io.sentry.Hint
import io.sentry.SentryEvent
import io.sentry.SentryOptions
import io.sentry.protocol.SentryException
import io.sentry.protocol.SentryStackFrame
import io.sentry.protocol.SentryStackTrace
import org.springframework.http.HttpMethod
import java.util.Collections
import java.util.IdentityHashMap

internal const val FAILED_REQUEST_HINT = "cherryk.failed-request"

/** [pathTemplate] is the matched route, such as `/api/v1/quizzes/{id}`, never the requested path. */
internal data class FailedRequest(
    val method: String,
    val pathTemplate: String?,
    val status: Int,
)

/**
 * Builds a new event from code locations and fixed values instead of removing
 * fields from [original]: messages, request data, users, and anything a later
 * SDK version adds are left out by default. Exception messages can contain
 * learner text, so events without an exception are dropped.
 */
internal fun allowlistedEvent(
    original: SentryEvent,
    hint: Hint,
    options: SentryOptions,
): SentryEvent? {
    val chain = original.throwable?.causeChain() ?: return null
    val request = hint.getAs(FAILED_REQUEST_HINT, FailedRequest::class.java)
    // The method is client input until routing has accepted it.
    val method = request?.method?.takeIf { HttpMethod.valueOf(it) in HttpMethod.values() }
    val errorCode = chain.firstNotNullOfOrNull(Throwable::stableErrorCode)

    return SentryEvent(original.timestamp).apply {
        eventId = original.eventId
        level = original.level
        platform = "java"
        release = options.release
        environment = options.environment
        // Sentry expects the root cause first.
        exceptions = chain.asReversed().map(Throwable::toSentryException)
        transaction = request?.pathTemplate
        request?.let { setTag("http.status_code", it.status.toString()) }
        method?.let { setTag("http.method", it) }
        errorCode?.let { setTag("error.code", it) }
        // A known failure is one issue per route wherever it was thrown. Anything
        // else keeps Sentry's stack trace grouping, so different bugs stay apart.
        errorCode?.let { code ->
            fingerprints = listOf(code, request?.pathTemplate.orEmpty()) + chain.map { it.javaClass.name }
        }
    }
}

/** This exception followed by its causes, tolerating a cyclic chain. */
internal fun Throwable.causeChain(): List<Throwable> {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    return generateSequence(this) { it.cause }.takeWhile(seen::add).toList()
}

private fun Throwable.toSentryException() =
    SentryException().also {
        it.type = javaClass.name.substringAfterLast('.')
        it.module = javaClass.name.substringBeforeLast('.', "")
        // Sentry expects the innermost call last.
        it.stacktrace = SentryStackTrace(stackTrace.map(StackTraceElement::toSentryFrame).asReversed())
    }

private fun StackTraceElement.toSentryFrame() =
    SentryStackFrame().also {
        it.module = className
        it.function = methodName
        it.filename = fileName
        it.lineno = lineNumber.takeIf { line -> line > 0 }
        it.isInApp = className.startsWith("io.github.dobbylee.cherryk.")
    }

/** Only our own exceptions with compile-time constant codes; provider responses never reach them. */
private fun Throwable.stableErrorCode(): String? =
    when (this) {
        is UsageCapacityReachedException -> code
        is CorrectionOutputException -> code
        is CorrectionProviderException -> code
        is OcrProviderException -> code
        is AdminQuizApplicationException -> code
        is QuizDraftProviderException -> code
        else -> null
    }
