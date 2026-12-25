package io.github.dobbylee.cherryk.infrastructure.errortracking

import io.github.dobbylee.cherryk.infrastructure.security.LocalAuthenticationFilter
import io.github.dobbylee.cherryk.infrastructure.security.MaintenanceModeFilter
import io.sentry.SentryEvent
import java.time.Clock

/**
 * Keeps one outage from spending the monthly event quota. Within each clock
 * hour a failure is sent once and at most [MAX_EVENTS_PER_WINDOW] different
 * failures are sent, which stays below 5,000 events in a 31-day month. State is
 * per process; metrics, not Sentry, show how often a failure happened.
 */
internal class SentryEventBudget(
    private val clock: Clock,
) {
    private var window = Long.MIN_VALUE
    private val sent = mutableSetOf<List<String>>()

    @Synchronized
    fun tryAcquire(signature: List<String>): Boolean {
        val currentWindow = clock.instant().epochSecond / WINDOW_SECONDS
        if (currentWindow != window) {
            window = currentWindow
            sent.clear()
        }
        // A rejected signature is not remembered, so it can be sent in a later window.
        return sent.size < MAX_EVENTS_PER_WINDOW && sent.add(signature)
    }

    private companion object {
        const val WINDOW_SECONDS = 3_600L
        const val MAX_EVENTS_PER_WINDOW = 5
    }
}

/**
 * Identifies the failure in an allowlisted event. Known failures already have a
 * fingerprint. Others add where they were thrown, because the same exception
 * type on the same route can be a different bug.
 */
internal fun SentryEvent.failureSignature(): List<String> {
    fingerprints?.let { return it }
    val exceptions = exceptions.orEmpty()
    return listOf(transaction.orEmpty()) + exceptions.map { "${it.module}.${it.type}" } + throwLocation().orEmpty()
}

/** The innermost application frame of the deepest cause that has one, or else the innermost frame. */
private fun SentryEvent.throwLocation(): String? {
    val stacks = exceptions.orEmpty().map { it.stacktrace?.frames.orEmpty() }
    val frame =
        stacks.firstNotNullOfOrNull { frames ->
            frames.lastOrNull { it.isInApp == true && it.module !in PASS_THROUGH_FILTERS }
        } ?: stacks.firstNotNullOfOrNull { it.lastOrNull() }
    return frame?.let { "${it.module}.${it.function}:${it.lineno}" }
}

/** On the stack of nearly every request, so they locate nothing. */
private val PASS_THROUGH_FILTERS =
    setOf(
        ServerErrorReportingFilter::class.java.name,
        MaintenanceModeFilter::class.java.name,
        LocalAuthenticationFilter::class.java.name,
    )
