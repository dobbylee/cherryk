package io.github.dobbylee.cherryk.application.auth

import org.springframework.transaction.PlatformTransactionManager
import java.sql.SQLException
import java.time.Instant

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
    fun delete(userId: Long): Boolean = deleteIf(userId) { true }

    /**
     * Deletes the account only if it is still unfinished once its row is locked. A sign-in,
     * refresh, or age confirmation changes that row, so none of them can be overlooked.
     */
    fun deleteUnfinished(
        userId: Long,
        inactiveSince: Instant,
    ): Boolean = deleteIf(userId) { store.isUnfinishedAccount(userId, inactiveSince) }

    private fun deleteIf(
        userId: Long,
        condition: () -> Boolean,
    ): Boolean {
        repeat(MAX_DEADLOCK_RETRIES) {
            try {
                return deleteOnce(userId, condition)
            } catch (exception: RuntimeException) {
                if (!exception.isDeadlock()) {
                    throw exception
                }
            }
        }
        return deleteOnce(userId, condition)
    }

    private fun deleteOnce(
        userId: Long,
        condition: () -> Boolean,
    ): Boolean =
        transactions.execute {
            if (!store.lockUser(userId, UserRowLock.DELETE) || !condition()) {
                return@execute false
            }
            store.deleteSpringSessions(userId)
            store.deleteUser(userId)
            true
        }

    private fun Throwable.isDeadlock(): Boolean =
        generateSequence(this) { it.cause }
            .any { it is SQLException && it.sqlState == DEADLOCK_DETECTED }

    private companion object {
        const val MAX_DEADLOCK_RETRIES = 2
        const val DEADLOCK_DETECTED = "40P01"
    }
}
