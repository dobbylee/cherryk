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
import java.time.Duration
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
     * Throws [AccountExportLimitedException] after too many downloads, without recording one.
     */
    fun export(
        session: SessionOwner,
        write: (AccountDataExport) -> Unit,
    ) {
        val exportedAt = transactions.execute { record(session) }
        val account = accountReader.find(session.userId) ?: throw AccountDeletedException()
        write(
            AccountDataExport(
                exportedAt = exportedAt,
                account = account,
                sections = exporters.flatMap { it.sections(session.userId).toList() }.toMap(),
            ),
        )
        if (!presence.exists(session.userId)) {
            throw AccountDeletedException()
        }
    }

    private fun record(session: SessionOwner): Instant {
        // Simultaneous downloads wait here, so each one counts those before it.
        if (!store.lockUser(session.userId, UserRowLock.UPDATE)) {
            throw AccountDeletedException()
        }
        val now = clock.instant()
        val recent = store.findEventTimes(session.userId, AuthEventType.DATA_EXPORTED, after = now - LIMIT_WINDOW)
        if (recent.size >= MAX_EXPORTS) {
            val nextAllowed = recent[recent.size - MAX_EXPORTS] + LIMIT_WINDOW
            throw AccountExportLimitedException(retryAfterSeconds = (Duration.between(now, nextAllowed).toMillis() + 999) / 1000)
        }
        store.recordEvent(session.userId, session.sessionId, AuthEventType.DATA_EXPORTED, now)
        return now
    }

    private companion object {
        const val MAX_EXPORTS = 5
        val LIMIT_WINDOW: Duration = Duration.ofHours(1)
    }
}

class AccountExportLimitedException(
    val retryAfterSeconds: Long,
) : RuntimeException("You can download your data up to 5 times an hour. Please try again later.")
