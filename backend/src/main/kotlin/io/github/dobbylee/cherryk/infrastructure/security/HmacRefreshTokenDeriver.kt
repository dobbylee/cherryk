package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.application.auth.RefreshTokenDeriver

class HmacRefreshTokenDeriver(
    authKeys: AuthKeys,
) : RefreshTokenDeriver {
    private val keys = authKeys.keysFor(AuthKeyPurpose.REFRESH_ROTATION)

    override fun nextTokens(previousToken: ByteArray): List<ByteArray> {
        require(previousToken.size == REFRESH_TOKEN_BYTES) { "A refresh token must be $REFRESH_TOKEN_BYTES bytes." }
        return keys.map { hmacSha256(it.bytes, previousToken) }
    }

    private companion object {
        const val REFRESH_TOKEN_BYTES = 32
    }
}
