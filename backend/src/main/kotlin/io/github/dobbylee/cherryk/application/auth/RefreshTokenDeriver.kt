package io.github.dobbylee.cherryk.application.auth

/**
 * Derives the refresh token that follows [previousToken]. Returns one candidate
 * per configured key, the signing key first, so a retry still matches during a
 * key change. Tokens are raw bytes and must never be stored or logged.
 */
fun interface RefreshTokenDeriver {
    fun nextTokens(previousToken: ByteArray): List<ByteArray>
}
