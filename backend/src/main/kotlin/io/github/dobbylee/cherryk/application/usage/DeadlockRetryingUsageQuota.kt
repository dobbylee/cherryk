package io.github.dobbylee.cherryk.application.usage

import io.github.dobbylee.cherryk.application.retryingDeadlocks

/**
 * Wraps the transactional quota service, whose transactions lock usage rows in another
 * order than an account deletion. When PostgreSQL aborts the usage side, the retry waits
 * for the deletion: it then succeeds if the account still exists and fails on its foreign
 * key if not. A commit locks one row and cannot deadlock.
 */
class DeadlockRetryingUsageQuota(
    private val delegate: UsageQuota,
) : UsageQuota {
    override fun reserve(
        userId: Long,
        feature: UsageFeature,
        units: Long,
    ): UsageReservation = retryingDeadlocks(MAX_RETRIES) { delegate.reserve(userId, feature, units) }

    override fun commit(reservation: UsageReservation) = delegate.commit(reservation)

    override fun release(reservation: UsageReservation) =
        retryingDeadlocks(MAX_RETRIES) { delegate.release(reservation) }

    private companion object {
        const val MAX_RETRIES = 1
    }
}
