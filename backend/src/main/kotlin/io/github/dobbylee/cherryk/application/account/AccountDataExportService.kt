package io.github.dobbylee.cherryk.application.account

import io.github.dobbylee.cherryk.application.auth.AccountDeletedException
import io.github.dobbylee.cherryk.application.auth.AccountPresence
import io.github.dobbylee.cherryk.application.auth.AuthEventType
import io.github.dobbylee.cherryk.application.auth.AuthSessionStore
import io.github.dobbylee.cherryk.application.auth.OwnedTransactions
import io.github.dobbylee.cherryk.application.auth.SessionOwner
import io.github.dobbylee.cherryk.application.auth.UserRowLock
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock
import java.time.Instant

fun interface ExportedAccountReader {
    fun find(userId: Long): ExportedAccount?
}

/** Contributes the records of one feature. Every table that is deleted with an account needs one or a stated exclusion. */
fun interface AccountDataExporter {
    /** Records of this user by section name. They are read from the database while the sequence is consumed. */
    fun sections(userId: Long): Map<String, Sequence<Any>>
}

class AccountDataExport(
    val exportedAt: Instant,
    val account: ExportedAccount,
    val sections: Map<String, Sequence<Any>>,
)

class AccountDataExportService(
    private val store: AuthSessionStore,
    private val accountReader: ExportedAccountReader,
    private val exporters: List<AccountDataExporter>,
    private val presence: AccountPresence,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) {
    private val transactions = OwnedTransactions(transactionManager)

    /**
     * Records the download and passes the data to [write]. The record comes first, because
     * data may leave the server even when [write] fails.
     *
     * Throws [AccountDeletedException] when the account is gone, also when that happened
     * during [write]: the remaining sections were then empty, so the output is not complete.
     */
    fun export(
        session: SessionOwner,
        write: (AccountDataExport) -> Unit,
    ) {
        val now = clock.instant()
        val recorded =
            transactions.execute {
                store.lockUser(session.userId, UserRowLock.EXISTS).also { exists ->
                    if (exists) {
                        store.recordEvent(session.userId, session.sessionId, AuthEventType.DATA_EXPORTED, now)
                    }
                }
            }
        val account = if (recorded) accountReader.find(session.userId) else null
        write(
            AccountDataExport(
                exportedAt = now,
                account = account ?: throw AccountDeletedException(),
                sections = exporters.flatMap { it.sections(session.userId).toList() }.toMap(),
            ),
        )
        if (!presence.exists(session.userId)) {
            throw AccountDeletedException()
        }
    }
}
