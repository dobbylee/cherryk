package io.github.dobbylee.cherryk.application.auth

import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate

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
        return template.execute { block() }
    }
}
