package io.github.dobbylee.cherryk.application.auth

/** The account was deleted while a request of its owner was running. Answered like a request that is not signed in. */
class AccountDeletedException : RuntimeException("The account no longer exists.")

fun interface AccountPresence {
    /** Waits for a running deletion of the account, so the answer already includes its outcome. */
    fun exists(userId: Long): Boolean
}

/**
 * Runs [block] and reports any failure as [AccountDeletedException] when the account is
 * gone, because then the deletion caused it. [block] must have ended its transactions
 * when it returns, or the check would wait for a deletion that waits for them.
 */
fun <T> AccountPresence.whileExists(
    userId: Long,
    block: () -> T,
): T =
    try {
        block()
    } catch (failure: RuntimeException) {
        val exists =
            try {
                exists(userId)
            } catch (checkFailure: RuntimeException) {
                failure.addSuppressed(checkFailure)
                true
            }
        // The original failure is dropped on purpose: it is expected and must not be reported.
        throw if (exists) failure else AccountDeletedException()
    }
