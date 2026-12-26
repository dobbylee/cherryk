package io.github.dobbylee.cherryk.presentation

private val POSITIVE_LONG = Regex("[1-9]\\d*")

/** Accepts a single notation of each number: no sign and no leading zeros. */
fun String.toPositiveLongOrNull(): Long? = takeIf(POSITIVE_LONG::matches)?.toLongOrNull()
