package io.github.dobbylee.cherryk.application.usage

import java.time.Instant
import java.time.LocalDate

enum class UsageFeature(
    val databaseValue: String,
) {
    CORRECTION("correction"),
    OCR("ocr"),
    SPEECH_TRANSCRIPTION("speech_transcription"),
    PRONUNCIATION_ASSESSMENT("pronunciation_assessment"),
}

enum class UsageReservationStatus(
    val databaseValue: String,
) {
    RESERVED("reserved"),
    COMMITTED("committed"),
    RELEASED("released"),
    ;

    companion object {
        fun fromDatabase(value: String): UsageReservationStatus =
            entries.firstOrNull { it.databaseValue == value }
                ?: error("Unsupported usage reservation status: $value")
    }
}

data class UsageReservation(
    val id: Long,
    val feature: UsageFeature,
    val units: Long,
)

interface UsageQuota {
    fun reserve(
        userId: Long,
        feature: UsageFeature,
        units: Long,
    ): UsageReservation

    fun commit(reservation: UsageReservation)

    fun release(reservation: UsageReservation)
}

fun interface DailyUsageLimitPolicy {
    fun limitFor(feature: UsageFeature): Long
}

/**
 * Service-wide daily unit budget per feature, summed across all users. A
 * non-positive budget blocks the feature entirely (fail-closed).
 */
fun interface GlobalDailyUsageLimitPolicy {
    fun limitFor(feature: UsageFeature): Long
}

sealed interface UsageReserveOutcome {
    data class Reserved(
        val reservationId: Long,
    ) : UsageReserveOutcome

    data object UserLimitReached : UsageReserveOutcome

    data object GlobalCapacityReached : UsageReserveOutcome
}

interface UsageReservationStore {
    fun tryReserve(
        userId: Long,
        usageDate: LocalDate,
        feature: UsageFeature,
        units: Long,
        limit: Long,
        globalLimit: Long,
        now: Instant,
    ): UsageReserveOutcome

    fun tryCommit(
        reservationId: Long,
        now: Instant,
    ): Boolean

    fun tryRelease(
        reservationId: Long,
        now: Instant,
    ): UsageReleaseResult

    fun findStatus(reservationId: Long): UsageReservationStatus?
}

enum class UsageReleaseResult {
    NO_CHANGE,
    RELEASED,
    INCONSISTENT,
}

class UsageLimitExceededException(
    val feature: UsageFeature,
) : RuntimeException(feature.limitMessage) {
    val code = "daily_limit_reached"
}

class UsageCapacityReachedException(
    val feature: UsageFeature,
    val retryAfterSeconds: Long,
) : RuntimeException(feature.capacityMessage) {
    val code = "usage_capacity_reached"
}

class UsageReservationStateException(
    message: String,
) : RuntimeException(message)

private val UsageFeature.limitMessage: String
    get() =
        when (this) {
            UsageFeature.CORRECTION ->
                "Daily correction limit reached. Try again tomorrow."
            UsageFeature.OCR ->
                "Daily photo upload limit reached. Try again tomorrow."
            UsageFeature.SPEECH_TRANSCRIPTION,
            UsageFeature.PRONUNCIATION_ASSESSMENT,
            -> "Daily voice practice limit reached. Try again tomorrow."
        }

private val UsageFeature.capacityMessage: String
    get() =
        when (this) {
            UsageFeature.CORRECTION ->
                "CherryK has reached today's correction capacity. Please try again later."
            UsageFeature.OCR ->
                "CherryK has reached today's photo upload capacity. Please try again later."
            UsageFeature.SPEECH_TRANSCRIPTION,
            UsageFeature.PRONUNCIATION_ASSESSMENT,
            -> "CherryK has reached today's voice practice capacity. Please try again later."
        }
