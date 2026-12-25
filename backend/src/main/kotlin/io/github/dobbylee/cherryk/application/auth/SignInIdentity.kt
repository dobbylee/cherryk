package io.github.dobbylee.cherryk.application.auth

/** Who signed in, as proven by this sign-in rather than by stored profile data. */
sealed interface SignInIdentity {
    val loginMethod: LoginMethod

    /**
     * Claims of the ID token verified in this sign-in. [toString] is redacted so the
     * email and subject cannot reach a log by accident.
     */
    class Google(
        val issuer: String,
        val subject: String,
        val email: String?,
        val emailVerified: Boolean,
    ) : SignInIdentity {
        override val loginMethod = LoginMethod.GOOGLE

        override fun toString() = "SignInIdentity.Google(redacted)"
    }

    /** The local development sign-in. It carries no claims, so it can never earn a stored role. */
    data object Local : SignInIdentity {
        override val loginMethod = LoginMethod.LOCAL
    }
}
