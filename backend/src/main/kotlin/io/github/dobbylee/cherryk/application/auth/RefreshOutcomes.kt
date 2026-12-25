package io.github.dobbylee.cherryk.application.auth

enum class RefreshOutcome {
    ROTATED,

    /** The previous token came back within the grace period. */
    REPEATED,

    /** Includes a missing or malformed cookie. */
    UNKNOWN,
    EXPIRED,

    /** A rise right after a deployment means real users are being signed out. */
    REUSED,
    UNAVAILABLE,
}

fun interface RefreshOutcomes {
    fun record(outcome: RefreshOutcome)
}
