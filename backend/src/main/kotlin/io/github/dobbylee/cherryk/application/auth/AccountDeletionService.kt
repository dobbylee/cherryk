package io.github.dobbylee.cherryk.application.auth

import io.github.dobbylee.cherryk.application.retryingDeadlocks
import org.springframework.transaction.PlatformTransactionManager

/** Deletes an account and everything it owns in one transaction. */
class AccountDeletionService(
    private val store: AuthSessionStore,
    transactionManager: PlatformTransactionManager,
) {
    private val transactions = OwnedTransactions(transactionManager)

    /**
     * Returns false when the account no longer exists.
     *
     * A usage reservation locks its counter before the foreign key check locks the
     * user, the reverse of this deletion, so PostgreSQL may abort the deletion as a
     * deadlock victim. The whole transaction then runs again.
     */
    fun delete(userId: Long): Boolean = retryingDeadlocks(MAX_DEADLOCK_RETRIES) { deleteOnce(userId) }

    private fun deleteOnce(userId: Long): Boolean =
        transactions.execute {
            if (!store.lockUser(userId, UserRowLock.DELETE)) {
                return@execute false
            }
            store.deleteSpringSessions(userId)
            store.deleteUser(userId)
            true
        }

    private companion object {
        const val MAX_DEADLOCK_RETRIES = 2
    }
}
