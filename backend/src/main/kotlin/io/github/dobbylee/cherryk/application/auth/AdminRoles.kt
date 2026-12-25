package io.github.dobbylee.cherryk.application.auth

import java.time.Instant

/** Persistence for the admin role. A revoked role keeps its row, which blocks a new first grant. */
interface AdminRoleStore {
    /**
     * Grants the role unless [userId] already has a role row, active or revoked.
     * [issuer] and [subject] must belong to [userId]. Returns true only when this
     * call created the row.
     */
    fun grantFirst(
        userId: Long,
        issuer: String,
        subject: String,
        now: Instant,
    ): Boolean

    fun hasActiveRole(userId: Long): Boolean
}

/**
 * Decides who receives the admin role at sign-in. `ADMIN_EMAILS` is used for the
 * first grant only: removing an email from it does not revoke a granted role.
 */
class AdminBootstrap(
    adminEmails: String,
    private val roles: AdminRoleStore,
) {
    private val allowedEmails =
        adminEmails
            .split(",")
            .map(::normalize)
            .filter(String::isNotEmpty)
            .toSet()

    /** Runs inside the sign-in transaction. Returns true when the role was newly granted. */
    fun grantIfListed(
        userId: Long,
        identity: SignInIdentity,
        now: Instant,
    ): Boolean =
        identity is SignInIdentity.Google &&
            identity.issuer == GOOGLE_ISSUER &&
            identity.emailVerified &&
            identity.email?.let(::normalize) in allowedEmails &&
            roles.grantFirst(userId, identity.issuer, identity.subject, now)

    private fun normalize(email: String) = email.trim().lowercase()
}
