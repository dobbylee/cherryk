package io.github.dobbylee.cherryk.learning.api

fun interface LearnerLock {
    /**
     * Lets only one transaction at a time write learning records of this learner or change
     * their time zone. Take it before any other lock. A time that is read after it is later
     * than that of every record saved before, which holds for quiz answers. The time of a
     * correction is read before, so corrections have no such order.
     *
     * Throws [LearnerMissingException] when the account was deleted.
     */
    fun lock(userId: Long)
}

class LearnerMissingException : RuntimeException("The learner no longer exists.")
