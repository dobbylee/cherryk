package io.github.dobbylee.cherryk.application.auth

import org.springframework.security.core.AuthenticatedPrincipal
import java.time.Instant

interface ApplicationUserPrincipal {
    val applicationUser: AuthenticatedUser
}

/** A user signed in through a device session. */
interface SessionPrincipal : ApplicationUserPrincipal {
    val loginMethod: LoginMethod
}

/** The signed-in user of one request, read from the database for that request. */
class SignedInPrincipal(
    override val applicationUser: AuthenticatedUser,
    val sessionId: Long,
    override val loginMethod: LoginMethod,
    val timeZone: String?,
    val ageConfirmed: Boolean,
) : SessionPrincipal,
    AuthenticatedPrincipal {
    val session: SessionOwner
        get() = SessionOwner(sessionId = sessionId, userId = applicationUser.id)

    override fun getName(): String = applicationUser.id.toString()

    override fun toString() = "SignedInPrincipal(redacted)"
}

fun interface SignedInPrincipals {
    /**
     * Returns null unless the device session exists, belongs to the user, and has not
     * expired. Reads without locks, so it may run on every request.
     */
    fun find(
        token: VerifiedAccessToken,
        now: Instant,
    ): SignedInPrincipal?
}
