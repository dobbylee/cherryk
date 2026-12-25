package io.github.dobbylee.cherryk.application.auth

fun interface AccessTokenIssuer {
    fun issue(
        userId: Long,
        sessionId: Long,
    ): IssuedAccessToken
}

/** A bearer credential. [toString] is redacted so it cannot reach a log by accident. */
class IssuedAccessToken(
    val value: String,
) {
    override fun toString() = "IssuedAccessToken(redacted)"
}

/**
 * Checks the token itself, without I/O. A verified token is not yet a signed-in
 * request: the caller must still find the session and user in the database.
 */
fun interface AccessTokenVerifier {
    /** Returns null for every malformed, expired, or untrusted token. */
    fun verify(token: String): VerifiedAccessToken?
}

data class VerifiedAccessToken(
    val userId: Long,
    val sessionId: Long,
)
