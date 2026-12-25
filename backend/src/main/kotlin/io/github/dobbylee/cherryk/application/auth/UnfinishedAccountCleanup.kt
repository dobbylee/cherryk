package io.github.dobbylee.cherryk.application.auth

import java.time.Clock
import java.time.Duration

/**
 * Deletes accounts whose owner signed up, never confirmed their age, and stayed away for
 * a day. [AuthSessionStore.isUnfinishedAccount] says which accounts qualify.
 */
class UnfinishedAccountCleanup(
    private val store: AuthSessionStore,
    private val deletion: AccountDeletionService,
    private val clock: Clock,
) {
    /**
     * Returns how many accounts were deleted. A failure is passed to [onFailure] and does
     * not keep the other accounts from being deleted.
     */
    fun run(onFailure: (RuntimeException) -> Unit): Int {
        val inactiveSince = clock.instant() - INACTIVITY
        return store.findUnfinishedAccounts(inactiveSince, MAX_ACCOUNTS).count { userId ->
            try {
                deletion.deleteUnfinished(userId, inactiveSince)
            } catch (exception: RuntimeException) {
                onFailure(exception)
                false
            }
        }
    }

    companion object {
        /** Published in the privacy notice. */
        val INACTIVITY: Duration = Duration.ofHours(24)

        /** The rest waits for the next run. */
        const val MAX_ACCOUNTS = 100
    }
}
