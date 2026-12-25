package io.github.dobbylee.cherryk.application.auth

interface ApplicationUserPrincipal {
    val applicationUser: AuthenticatedUser
}

/** A user signed in through a device session. */
interface SessionPrincipal : ApplicationUserPrincipal {
    val loginMethod: LoginMethod
}
