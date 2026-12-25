package io.github.dobbylee.cherryk.infrastructure.security

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.HttpMethod
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import kotlin.test.assertTrue

@SpringBootTest(
    properties = [
        "cherryk.maintenance.mode=write-frozen",
        "cherryk.maintenance.bypass-token=test-maintenance-token-with-32-characters",
    ],
)
@AutoConfigureMockMvc
class MaintenanceSecurityConfigurationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired @Qualifier("requestMappingHandlerMapping") private val mappings: RequestMappingHandlerMapping,
) : PostgreSqlIntegrationTest() {
    @Test
    fun `security chain blocks every application endpoint and the login flow before authentication`() {
        val endpoints =
            mappings.handlerMethods
                .filterValues { ".presentation" in it.beanType.packageName }
                .keys
                .flatMap { mapping ->
                    mapping.patternValues.flatMap { path -> mapping.methodsCondition.methods.map { it.asHttpMethod() to path } }
                }
        assertTrue(endpoints.contains(HttpMethod.POST to "/api/auth/refresh"))
        assertTrue(endpoints.contains(HttpMethod.POST to "/api/auth/logout"))
        val loginFlow = listOf("/api/auth/login/google", "/api/auth/login/local", "/api/auth/callback/google")

        (endpoints + loginFlow.map { HttpMethod.GET to it }).forEach { (method, path) ->
            mockMvc
                .perform(request(method, path.replace(Regex("\\{.*?}"), "1")))
                .andExpect(status().isServiceUnavailable)
                .andExpect(header().string("Retry-After", "300"))
                .andExpect(header().doesNotExist("Set-Cookie"))
                .andExpect(jsonPath("$.error.code").value("maintenance"))
        }
    }

    @Test
    fun `operator bypass reaches the configured security flow`() {
        mockMvc
            .perform(
                get("/api/auth/login/google")
                    .header(
                        "X-CherryK-Maintenance-Bypass",
                        "test-maintenance-token-with-32-characters",
                    ),
            ).andExpect(status().is3xxRedirection)
            .andExpect(cookie().exists("CHERRYK_OAUTH"))
            .andExpect(
                header().string(
                    "Location",
                    org.hamcrest.Matchers.containsString("accounts.google.com"),
                ),
            )
    }
}
