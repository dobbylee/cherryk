package io.github.dobbylee.cherryk.application.auth

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * An opaque 256-bit refresh token. The value leaves this type only through
 * [encode] for the cookie and [copyBytes] for derivation; the database gets
 * [sha256] only.
 */
class RefreshToken private constructor(
    private val bytes: ByteArray,
) {
    fun encode(): String = ENCODER.encodeToString(bytes)

    fun copyBytes(): ByteArray = bytes.copyOf()

    fun sha256(): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    override fun toString(): String = "RefreshToken(redacted)"

    companion object {
        private const val LENGTH = 32
        private const val ENCODED_LENGTH = 43
        private val ENCODER = Base64.getUrlEncoder().withoutPadding()
        private val DECODER = Base64.getUrlDecoder()

        fun generate(random: SecureRandom): RefreshToken = RefreshToken(ByteArray(LENGTH).also(random::nextBytes))

        fun fromBytes(bytes: ByteArray): RefreshToken {
            require(bytes.size == LENGTH) { "A refresh token must be $LENGTH bytes." }
            return RefreshToken(bytes.copyOf())
        }

        /** Returns null unless [value] is exactly what [encode] produces. */
        fun parse(value: String): RefreshToken? {
            if (value.length != ENCODED_LENGTH) {
                return null
            }
            val decoded =
                try {
                    DECODER.decode(value)
                } catch (_: IllegalArgumentException) {
                    return null
                }
            return RefreshToken(decoded).takeIf { decoded.size == LENGTH && it.encode() == value }
        }
    }
}
