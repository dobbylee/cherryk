package io.github.dobbylee.cherryk.application.usage

/**
 * Short-term per-user request rate limit for metered features. Checked before
 * a usage reservation is made, so a rejected request never reserves usage or
 * reaches a provider.
 */
interface UsageRateLimiter {
    /** Consumes one request token or throws [UsageRateLimitedException]. */
    fun acquire(
        userId: Long,
        feature: UsageFeature,
    )
}

/** Requests per minute allowed per user; non-positive blocks the feature. */
fun interface UsageRateLimitPolicy {
    fun requestsPerMinuteFor(feature: UsageFeature): Long
}

class UsageRateLimitedException(
    val feature: UsageFeature,
    val retryAfterSeconds: Long,
) : RuntimeException(feature.rateLimitMessage) {
    val code = "rate_limited"
}

private val UsageFeature.rateLimitMessage: String
    get() =
        when (this) {
            UsageFeature.CORRECTION ->
                "Too many correction requests. Please wait a moment and try again."
            UsageFeature.OCR ->
                "Too many photo uploads. Please wait a moment and try again."
            UsageFeature.SPEECH_TRANSCRIPTION,
            UsageFeature.PRONUNCIATION_ASSESSMENT,
            -> "Too many voice practice requests. Please wait a moment and try again."
        }
