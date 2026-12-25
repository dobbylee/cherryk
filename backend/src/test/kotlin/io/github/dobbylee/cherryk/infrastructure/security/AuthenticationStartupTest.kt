package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.CherryKBackendApplication
import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.builder.SpringApplicationBuilder
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.core.env.Environment
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/** Starts the application with its real defaults, which the shared test settings hide. */
@SpringBootTest
class AuthenticationStartupTest(
    @Autowired private val environment: Environment,
) : PostgreSqlIntegrationTest() {
    @Test
    fun `without keys the application starts only where local login works`() {
        listOf("true" to "true", "false" to "false").forEach { (secureCookies, localLogin) ->
            val failure =
                assertFails {
                    start("auth-keys" to "", "secure-cookies" to secureCookies, "local-login-enabled" to localLogin).close()
                }
            val messages = generateSequence(failure) { it.cause }.mapNotNull { it.message }.joinToString()
            assertContains(messages, "CHERRYK_AUTH_KEYS is not set.")
        }

        start("auth-keys" to "", "secure-cookies" to "false", "local-login-enabled" to "true").use { application ->
            assertEquals(302, application.request("/api/auth/login/local").statusCode())
        }
    }

    @Test
    fun `a malformed key stops the application even with local login and is not printed`() {
        val failure =
            assertFails {
                start("auth-keys" to "k1:not-a-secret", "secure-cookies" to "false", "local-login-enabled" to "true").close()
            }

        assertTrue(generateSequence(failure) { it.cause }.none { "not-a-secret" in it.message.orEmpty() })
    }

    @Test
    fun `secure cookies turn local login off and mark every cookie`() {
        start("secure-cookies" to "true", "local-login-enabled" to "true").use { application ->
            assertEquals(404, application.request("/api/auth/login/local").statusCode())

            val cookies =
                listOf("/api/auth/login/google", "/api/v1/auth/me")
                    .map { application.request(it) }
                    .flatMap { it.headers().allValues("Set-Cookie") }
            assertEquals(setOf("CHERRYK_OAUTH", "XSRF-TOKEN"), cookies.map { it.substringBefore('=') }.toSet())
            cookies.forEach { assertContains(it, "; Secure") }
        }
    }

    private fun start(vararg security: Pair<String, String>): ConfigurableApplicationContext {
        val database = listOf("url", "username", "password").map { "spring.datasource.$it" }
        val google = listOf("client-id", "client-secret").map { "spring.security.oauth2.client.registration.google.$it" }
        val arguments =
            (database + google).map { "--$it=${environment.getRequiredProperty(it)}" } +
                security.map { (name, value) -> "--cherryk.security.$name=$value" } +
                listOf("--server.port=0", "--cherryk.metrics.server.port=0", "--cherryk.metrics.server.address=127.0.0.1")
        return SpringApplicationBuilder(CherryKBackendApplication::class.java).run(*arguments.toTypedArray())
    }

    private fun ConfigurableApplicationContext.request(path: String): HttpResponse<Void> {
        val port = environment.getRequiredProperty("local.server.port")
        return HttpClient
            .newHttpClient()
            .send(HttpRequest.newBuilder(URI("http://localhost:$port$path")).build(), HttpResponse.BodyHandlers.discarding())
    }
}
