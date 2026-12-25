package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.application.auth.AccessTokenVerifier
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.application.auth.SignedInPrincipals
import io.github.dobbylee.cherryk.infrastructure.metrics.AuthMetrics
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import jakarta.servlet.DispatcherType
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpMethod
import org.springframework.security.authentication.AuthenticationServiceException
import org.springframework.security.config.annotation.web.builders.HttpSecurity
import org.springframework.security.config.http.SessionCreationPolicy
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter
import org.springframework.security.web.AuthenticationEntryPoint
import org.springframework.security.web.SecurityFilterChain
import org.springframework.security.web.access.intercept.AuthorizationFilter
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository
import org.springframework.security.web.context.SecurityContextHolderFilter
import org.springframework.security.web.csrf.CookieCsrfTokenRepository
import org.springframework.security.web.csrf.CsrfException
import tools.jackson.databind.ObjectMapper
import java.time.Clock

/**
 * Builds the only filter chain. Two things must stay out of it: beans of a filter type,
 * which the servlet container would also run on its own, and the `oauth2ResourceServer`
 * DSL, which exempts every request that carries a token from CSRF protection.
 */
@Configuration
class SecurityConfiguration(
    objectMapper: ObjectMapper,
    private val oidcUserService: ProvisioningOidcUserService,
    private val identityResolver: OidcIdentityResolver,
    private val clientRegistrations: ClientRegistrationRepository,
    private val adminAuthorizationManager: AdminRoleAuthorizationManager,
    private val accessTokenVerifier: AccessTokenVerifier,
    private val signedInPrincipals: SignedInPrincipals,
    private val deviceSignIn: DeviceSignIn,
    private val authKeys: AuthKeys,
    private val authCookies: AuthCookies,
    private val authMetrics: AuthMetrics,
    private val clock: Clock,
    @Value("\${cherryk.security.secure-cookies:true}")
    private val secureCookies: Boolean,
    @Value("\${cherryk.maintenance.mode:off}")
    private val maintenanceMode: String,
    @Value("\${cherryk.maintenance.bypass-token:}")
    private val maintenanceBypassToken: String,
    @Value("\${cherryk.security.local-login-enabled:false}")
    private val localLoginEnabled: Boolean,
    @Value("\${cherryk.security.local-login-email:local@cherryk.invalid}")
    private val localLoginEmail: String,
    @Value("\${cherryk.security.local-login-display-name:Local Learner}")
    private val localLoginDisplayName: String,
) {
    private val errors = SecurityErrorResponses(objectMapper)
    private val maintenanceFilter =
        MaintenanceModeFilter(
            objectMapper = objectMapper,
            writeFrozenEnabled = maintenanceMode == WRITE_FROZEN_MODE,
            bypassToken = maintenanceBypassToken,
            secureCookies = secureCookies,
        )

    @Bean
    fun securityFilterChain(http: HttpSecurity): SecurityFilterChain {
        val authenticationEntryPoint = AuthenticationEntryPoint { _, response, _ -> errors.unauthorized(response) }
        val loginFailureHandler = SessionlessLoginFailureHandler(authMetrics)

        http
            .sessionManagement { it.sessionCreationPolicy(SessionCreationPolicy.STATELESS) }
            // Stateless is not enough: without this repository every signed-in request looks like a
            // new login to the session filter, which then replaces the CSRF token of the browser.
            .securityContext { it.securityContextRepository(RequestAttributeSecurityContextRepository()) }
            .authorizeHttpRequests { requests ->
                requests
                    // The original request was already authorized. Without this, an unexpected
                    // failure of a signed-out request turns into a 401, which means "signed out".
                    .dispatcherTypeMatchers(DispatcherType.ERROR)
                    .permitAll()
                    .requestMatchers(
                        "/actuator/health",
                        "/actuator/health/**",
                        "/api/v1/auth/me",
                        "/api/auth/login/**",
                        "/api/auth/callback/**",
                    ).permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/auth/refresh", "/api/auth/logout")
                    .permitAll()
                    .requestMatchers("/api/v1/admin/**")
                    .access(adminAuthorizationManager)
                    .anyRequest()
                    .authenticated()
            }.oauth2Login { oauth ->
                oauth
                    .authorizedClientRepository(DiscardingAuthorizedClientRepository())
                    .successHandler(OidcLoginSuccessHandler(deviceSignIn))
                    .failureHandler(loginFailureHandler)
                    .authorizationEndpoint { authorization ->
                        authorization
                            .baseUri("/api/auth/login")
                            .authorizationRequestRepository(
                                SignedCookieAuthorizationRequestRepository(clientRegistrations, authKeys, authCookies, clock),
                            )
                    }.redirectionEndpoint { it.baseUri("/api/auth/callback/*") }
                    .userInfoEndpoint { it.oidcUserService(oidcUserService) }
            }.csrf { csrf ->
                csrf
                    // Also sends XSRF-TOKEN with every response to a browser that lacks it. It ends with
                    // the browser session, and the refresh after a 401 needs it.
                    .spa()
                    .csrfTokenRepository(csrfTokenRepository())
                    .requireCsrfProtectionMatcher(CookieCsrfProtectionMatcher())
            }.logout { it.disable() }
            .httpBasic { it.disable() }
            .formLogin { it.disable() }
            .requestCache { it.disable() }
            .exceptionHandling { exceptions ->
                exceptions
                    .authenticationEntryPoint(authenticationEntryPoint)
                    // Signed-out requests reach the entry point instead. CSRF failures are the
                    // exception: they come before authentication, so the cookies decide.
                    .accessDeniedHandler { request, response, exception ->
                        if (exception is CsrfException && !AuthCookies.isPresent(request)) {
                            errors.unauthorized(response)
                        } else {
                            errors.forbidden(response)
                        }
                    }
            }

        http
            .addFilterBefore(maintenanceFilter, SecurityContextHolderFilter::class.java)
            .addFilterBefore(SessionlessRequestFilter(), SecurityContextHolderFilter::class.java)
            .addFilterBefore(
                LocalAuthenticationFilter(
                    enabled = localLoginEnabled && !secureCookies,
                    identityResolver = identityResolver,
                    deviceSignIn = deviceSignIn,
                    failureHandler = loginFailureHandler,
                    email = localLoginEmail,
                    displayName = localLoginDisplayName,
                ),
                OAuth2AuthorizationRequestRedirectFilter::class.java,
            ).addFilter(accessTokenFilter(authenticationEntryPoint))
            .addFilterAfter(AgeConfirmationFilter(errors), BearerTokenAuthenticationFilter::class.java)
            .addFilterBefore(AdminRoleFailureFilter(errors), AuthorizationFilter::class.java)

        return http.build()
    }

    private fun accessTokenFilter(authenticationEntryPoint: AuthenticationEntryPoint) =
        BearerTokenAuthenticationFilter(
            AccessTokenAuthenticationManager(accessTokenVerifier, signedInPrincipals, clock),
            RequestAccessTokenConverter(),
        ).apply {
            setAuthenticationEntryPoint(authenticationEntryPoint)
            setAuthenticationFailureHandler { request, response, exception ->
                if (exception is AuthenticationServiceException) {
                    errors.unavailable(request, response, exception)
                } else {
                    errors.unauthorized(response)
                }
            }
        }

    private fun csrfTokenRepository() =
        CookieCsrfTokenRepository.withHttpOnlyFalse().apply {
            setCookiePath("/")
            setCookieCustomizer { cookie ->
                cookie
                    .httpOnly(false)
                    .secure(secureCookies)
                    .sameSite("Lax")
            }
        }
}
