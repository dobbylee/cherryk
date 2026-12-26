package io.github.dobbylee.cherryk.learning.api

fun interface ActivityDates {
    /**
     * Call in the same transaction before storing a new time zone. Gives every activity
     * without a date the one it had so far, so that the change does not move past days.
     * Without an earlier time zone the new one counts. Does nothing for a deleted account.
     */
    fun settle(
        userId: Long,
        newTimeZone: String,
    )
}
