package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.AccessTokenIssuer
import io.github.dobbylee.cherryk.application.auth.AccessTokenVerifier
import io.github.dobbylee.cherryk.application.auth.RefreshTokenDeriver
import io.github.dobbylee.cherryk.platform.web.AuthCookies
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ApplicationContext
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository
import org.springframework.security.oauth2.jwt.JwtDecoder
import kotlin.test.assertEquals

/** Until the switch to token authentication, the application starts without any auth key. */
@SpringBootTest
class AuthKeysNotWiredTest : PostgreSqlIntegrationTest() {
    @Autowired
    private lateinit var context: ApplicationContext

    @Test
    fun `the application starts without keys and registers no token support`() {
        listOf(
            AuthKeys::class.java,
            AccessTokenIssuer::class.java,
            AccessTokenVerifier::class.java,
            RefreshTokenDeriver::class.java,
            JwtDecoder::class.java,
            AuthCookies::class.java,
            AuthorizationRequestRepository::class.java,
            SessionlessLoginFailureHandler::class.java,
            DiscardingAuthorizedClientRepository::class.java,
        ).forEach { assertEquals(emptyList(), context.getBeanNamesForType(it).toList()) }
    }
}
