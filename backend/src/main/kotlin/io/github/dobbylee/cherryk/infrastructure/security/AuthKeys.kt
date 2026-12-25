package io.github.dobbylee.cherryk.infrastructure.security

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Changing a label invalidates everything already signed or derived for that purpose. */
enum class AuthKeyPurpose(
    internal val label: String,
) {
    ACCESS_JWT("cherryk/access-jwt/v1"),
    OAUTH_STATE("cherryk/oauth-state/v1"),
    REFRESH_ROTATION("cherryk/refresh-rotation/v1"),
}

/**
 * The secrets from `CHERRYK_AUTH_KEYS`. They are only used through [keysFor], so a
 * token made for one purpose never passes the check of another.
 */
class AuthKeys private constructor(
    private val secrets: List<NamedSecret>,
) {
    /** The signing key first, followed by the keys that only verify. */
    fun keysFor(purpose: AuthKeyPurpose): List<PurposeKey> =
        secrets.map { PurposeKey(it.name, hmacSha256(it.secret, purpose.label.toByteArray(Charsets.UTF_8))) }

    override fun toString() = "AuthKeys(redacted)"

    private class NamedSecret(
        val name: String,
        val secret: ByteArray,
    )

    companion object {
        private const val SECRET_BYTES = 32
        private val NAME = Regex("[a-z0-9-]{1,16}")

        /**
         * Parses `name:base64url[,name:base64url]`. Errors point at an entry by position
         * and carry no cause, because either could repeat part of a secret.
         */
        fun parse(configured: String): AuthKeys {
            require(configured.isNotBlank()) { "CHERRYK_AUTH_KEYS is not set." }
            val secrets =
                configured.split(',').mapIndexed { index, entry ->
                    val name = entry.substringBefore(':', missingDelimiterValue = "")
                    require(NAME.matches(name)) {
                        "CHERRYK_AUTH_KEYS entry ${index + 1} must start with a name of 1 to 16 characters from a-z, 0-9 and '-', then ':'."
                    }
                    val secret = decode(entry.substringAfter(':'))
                    require(secret?.size == SECRET_BYTES) {
                        "CHERRYK_AUTH_KEYS entry ${index + 1} must be $SECRET_BYTES bytes in base64url."
                    }
                    NamedSecret(name, secret)
                }
            require(secrets.distinctBy { it.name }.size == secrets.size) {
                "CHERRYK_AUTH_KEYS names must be unique."
            }
            return AuthKeys(secrets)
        }

        /** Keys that last until the process stops. Only for local development. */
        fun generate(): AuthKeys {
            val secret = ByteArray(SECRET_BYTES).also(SecureRandom()::nextBytes)
            return AuthKeys(listOf(NamedSecret("local", secret)))
        }

        private fun decode(value: String): ByteArray? =
            try {
                Base64.getUrlDecoder().decode(value)
            } catch (_: IllegalArgumentException) {
                null
            }
    }
}

class PurposeKey internal constructor(
    val name: String,
    internal val bytes: ByteArray,
) {
    override fun toString() = "PurposeKey(redacted)"
}

internal fun hmacSha256(
    key: ByteArray,
    message: ByteArray,
): ByteArray =
    Mac
        .getInstance("HmacSHA256")
        .apply { init(SecretKeySpec(key, algorithm)) }
        .doFinal(message)
