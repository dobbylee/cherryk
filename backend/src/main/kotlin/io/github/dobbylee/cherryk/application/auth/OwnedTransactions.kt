package io.github.dobbylee.cherryk.application.auth

import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate

/**
 * The commit itself failed, for example because the connection broke while waiting
 * for the answer. The changes may or may not have been stored.
 */
class UnconfirmedCommitException(
    cause: RuntimeException,
) : RuntimeException("The commit could not be confirmed.", cause)

/**
 * Runs a block in a new READ COMMITTED transaction that is committed when the
 * block returns. Joining an outer transaction is refused: its rollback would
 * undo a session revocation, and a deadlock retry could not start over.
 */
internal class OwnedTransactions(
    transactionManager: PlatformTransactionManager,
) {
    private val template =
        TransactionTemplate(transactionManager).apply {
            isolationLevel = TransactionDefinition.ISOLATION_READ_COMMITTED
        }

    fun <T : Any> execute(block: () -> T): T {
        check(!TransactionSynchronizationManager.isActualTransactionActive()) {
            "Authentication changes must own their transaction."
        }
        var blockCompleted = false
        try {
            return template.execute { block().also { blockCompleted = true } }
        } catch (exception: RuntimeException) {
            // Before that point every failure rolls back.
            throw if (blockCompleted) UnconfirmedCommitException(exception) else exception
        }
    }
}
