package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.support.TestBrowser
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.jdbc.core.simple.JdbcClient
import kotlin.test.assertContains
import kotlin.test.assertEquals

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "cherryk.security.local-login-enabled=true",
        "cherryk.security.local-login-email=local@cherryk.invalid",
        "cherryk.security.admin-emails=local@cherryk.invalid",
    ],
)
class LocalAuthenticationConfigurationTest(
    @Autowired private val jdbcClient: JdbcClient,
    @LocalServerPort private val port: Int,
) : PostgreSqlIntegrationTest() {
    @Test
    fun `a local login is a learner and an admin without a stored role`() {
        val browser = TestBrowser(port)
        assertEquals("/", browser.visit(browser.uri(LocalAuthenticationFilter.LOCAL_LOGIN_PATH)).path)
        assertContains(browser.get("/api/v1/auth/me").body(), """"displayName":"Local Learner"""")
        jdbcClient.sql("UPDATE users SET age_confirmed_at = now() WHERE id = $LOCAL_USER_ID").update()

        assertEquals(204, browser.get("/api/v1/admin/access").statusCode())

        assertEquals("local", text("SELECT DISTINCT login_method FROM auth_sessions WHERE user_id = $LOCAL_USER_ID"))
        // The local account looks like a verified Google account with a listed address.
        assertEquals("0", text("SELECT count(*)::text FROM user_roles WHERE user_id = $LOCAL_USER_ID"))
        assertEquals(setOf("CHERRYK_ACCESS", "CHERRYK_REFRESH", "XSRF-TOKEN"), browser.receivedCookies)
    }

    private fun text(sql: String): String = jdbcClient.sql(sql).query(String::class.java).single()

    private companion object {
        const val LOCAL_USER_ID = "(SELECT user_id FROM user_identities WHERE subject = 'cherryk-local-development')"
    }
}
