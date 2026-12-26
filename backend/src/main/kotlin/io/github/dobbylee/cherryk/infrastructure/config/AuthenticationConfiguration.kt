package io.github.dobbylee.cherryk.infrastructure.config

import io.github.dobbylee.cherryk.application.account.AccountDataExportService
import io.github.dobbylee.cherryk.application.account.AccountDataExporter
import io.github.dobbylee.cherryk.application.account.AccountProfileService
import io.github.dobbylee.cherryk.application.account.AccountProfileStore
import io.github.dobbylee.cherryk.application.account.ExportedAccountReader
import io.github.dobbylee.cherryk.application.auth.AccessTokenIssuer
import io.github.dobbylee.cherryk.application.auth.AccessTokenVerifier
import io.github.dobbylee.cherryk.application.auth.AccountDeletionService
import io.github.dobbylee.cherryk.application.auth.AccountPresence
import io.github.dobbylee.cherryk.application.auth.AdminBootstrap
import io.github.dobbylee.cherryk.application.auth.AdminRoleStore
import io.github.dobbylee.cherryk.application.auth.AuthRecordCleanup
import io.github.dobbylee.cherryk.application.auth.AuthSessionService
import io.github.dobbylee.cherryk.application.auth.AuthSessionStore
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipals
import io.github.dobbylee.cherryk.application.auth.UnfinishedAccountCleanup
import io.github.dobbylee.cherryk.application.auth.UserRowLock
import io.github.dobbylee.cherryk.infrastructure.errortracking.SentryErrorTracking
import io.github.dobbylee.cherryk.infrastructure.metrics.AuthMetrics
import io.github.dobbylee.cherryk.infrastructure.persistence.account.JdbcAccountProfileStore
import io.github.dobbylee.cherryk.infrastructure.persistence.auth.JdbcAdminRoleStore
import io.github.dobbylee.cherryk.infrastructure.persistence.auth.JdbcAuthSessionStore
import io.github.dobbylee.cherryk.infrastructure.persistence.auth.JdbcSignedInPrincipals
import io.github.dobbylee.cherryk.infrastructure.security.AdminRoleAuthorizationManager
import io.github.dobbylee.cherryk.infrastructure.security.AuthKeys
import io.github.dobbylee.cherryk.infrastructure.security.DeviceSignIn
import io.github.dobbylee.cherryk.infrastructure.security.HmacRefreshTokenDeriver
import io.github.dobbylee.cherryk.infrastructure.security.JwtAccessTokenIssuer
import io.github.dobbylee.cherryk.infrastructure.security.JwtAccessTokenVerifier
import io.github.dobbylee.cherryk.infrastructure.security.WRITE_FROZEN_MODE
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import io.micrometer.core.instrument.MeterRegistry
import io.github.dobbylee.cherryk.learning.api.ActivityDates
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.transaction.PlatformTransactionManager
import java.time.Clock

/** Wires device sessions, tokens, roles, and account services. The filters are built in `SecurityConfiguration`. */
@Configuration
@EnableScheduling
class AuthenticationConfiguration(
    @Value("\${cherryk.security.secure-cookies:true}")
    private val secureCookies: Boolean,
    @Value("\${cherryk.security.local-login-enabled:false}")
    private val localLoginEnabled: Boolean,
) {
    /** Startup fails without keys, except where local login works. Tokens then end with the process. */
    @Bean
    fun authKeys(
        @Value("\${cherryk.security.auth-keys:}") configured: String,
    ): AuthKeys =
        if (configured.isBlank() && localLoginEnabled && !secureCookies) {
            AuthKeys.generate()
        } else {
            AuthKeys.parse(configured)
        }

    @Bean
    fun authCookies() = AuthCookies(secureCookies)

    @Bean
    fun authMetrics(registry: MeterRegistry) = AuthMetrics(registry)

    @Bean
    fun accessTokenIssuer(
        authKeys: AuthKeys,
        clock: Clock,
    ): AccessTokenIssuer = JwtAccessTokenIssuer(authKeys, clock)

    @Bean
    fun accessTokenVerifier(
        authKeys: AuthKeys,
        clock: Clock,
    ): AccessTokenVerifier = JwtAccessTokenVerifier(authKeys, clock)

    @Bean
    fun signedInPrincipals(jdbcClient: JdbcClient): SignedInPrincipals = JdbcSignedInPrincipals(jdbcClient)

    @Bean
    fun authSessionStore(jdbcClient: JdbcClient): AuthSessionStore = JdbcAuthSessionStore(jdbcClient)

    @Bean
    fun adminRoleStore(jdbcClient: JdbcClient): AdminRoleStore = JdbcAdminRoleStore(jdbcClient)

    @Bean
    fun adminRoleAuthorizationManager(roles: AdminRoleStore) =
        AdminRoleAuthorizationManager(roles, localLoginEnabled, secureCookies)

    @Bean
    fun authSessionService(
        store: AuthSessionStore,
        authKeys: AuthKeys,
        roles: AdminRoleStore,
        @Value("\${cherryk.security.admin-emails:}") adminEmails: String,
        clock: Clock,
        transactionManager: PlatformTransactionManager,
    ) = AuthSessionService(
        store,
        HmacRefreshTokenDeriver(authKeys),
        AdminBootstrap(adminEmails, roles),
        clock,
        transactionManager,
    )

    @Bean
    fun deviceSignIn(
        sessions: AuthSessionService,
        accessTokens: AccessTokenIssuer,
        authCookies: AuthCookies,
        metrics: AuthMetrics,
    ) = DeviceSignIn(sessions, accessTokens, authCookies, metrics)

    @Bean
    fun authRecordCleanupJob(
        store: AuthSessionStore,
        accountDeletion: AccountDeletionService,
        clock: Clock,
        transactionManager: PlatformTransactionManager,
        metrics: AuthMetrics,
        errorTracking: SentryErrorTracking,
        @Value("\${cherryk.maintenance.mode:off}") maintenanceMode: String,
    ) = AuthRecordCleanupJob(
        AuthRecordCleanup(store, clock, transactionManager),
        UnfinishedAccountCleanup(store, accountDeletion, clock),
        clock,
        metrics,
        errorTracking,
        writeFrozen = maintenanceMode == WRITE_FROZEN_MODE,
    )

    @Bean
    fun accountDeletionService(
        store: AuthSessionStore,
        transactionManager: PlatformTransactionManager,
    ) = AccountDeletionService(store, transactionManager)

    @Bean
    fun accountPresence(store: AuthSessionStore) = AccountPresence { userId -> store.lockUser(userId, UserRowLock.EXISTS) }

    @Bean
    fun accountProfileStore(jdbcClient: JdbcClient): AccountProfileStore = JdbcAccountProfileStore(jdbcClient)

    @Bean
    fun accountProfileService(
        store: AccountProfileStore,
        activityDates: ActivityDates,
        clock: Clock,
        transactionManager: PlatformTransactionManager,
    ) = AccountProfileService(store, activityDates, clock, transactionManager)

    @Bean
    fun accountDataExportService(
        store: AuthSessionStore,
        accountReader: ExportedAccountReader,
        exporters: List<AccountDataExporter>,
        presence: AccountPresence,
        clock: Clock,
        transactionManager: PlatformTransactionManager,
    ) = AccountDataExportService(store, accountReader, exporters, presence, clock, transactionManager)
}
