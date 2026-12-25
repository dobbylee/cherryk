package io.github.dobbylee.cherryk.application.auth

import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock
import java.time.Duration

data class AuthRecordCleanupResult(
    val expiredSessions: Int,
    val consumedTokens: Int,
    val events: Int,
)

/**
 * Deletes authentication records whose retention has ended. The published limit
 * is 90 days, so records are deleted at 89 to leave a day for missed runs and
 * skipped rows.
 */
class AuthRecordCleanup(
    private val store: AuthSessionStore,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) {
    private val transactions = OwnedTransactions(transactionManager)

    /** Each table commits separately, so a failure keeps the earlier deletions. */
    fun run(): AuthRecordCleanupResult {
        val now = clock.instant()
        val limit = now - RETENTION
        return AuthRecordCleanupResult(
            expiredSessions = transactions.execute { store.deleteExpiredSessions(now) },
            consumedTokens = transactions.execute { store.deleteTokensConsumedUntil(limit) },
            events = transactions.execute { store.deleteEventsUntil(limit) },
        )
    }

    private companion object {
        val RETENTION: Duration = Duration.ofDays(89)
    }
}
