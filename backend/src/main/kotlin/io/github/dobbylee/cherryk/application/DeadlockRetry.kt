package io.github.dobbylee.cherryk.application

import java.sql.SQLException

/**
 * Runs [block] again, at most [retries] times, when PostgreSQL chose its transaction as
 * the victim of a deadlock. The victim is rolled back completely, so [block] must own
 * its whole transaction: joining an outer one would repeat only a part of the work.
 */
internal fun <T> retryingDeadlocks(
    retries: Int,
    block: () -> T,
): T {
    repeat(retries) {
        try {
            return block()
        } catch (exception: RuntimeException) {
            if (!exception.isDeadlock()) {
                throw exception
            }
        }
    }
    return block()
}

private fun Throwable.isDeadlock(): Boolean =
    generateSequence(this) { it.cause }
        .any { it is SQLException && it.sqlState == DEADLOCK_DETECTED }

private const val DEADLOCK_DETECTED = "40P01"
