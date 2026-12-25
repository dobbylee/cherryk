package io.github.dobbylee.cherryk.presentation.auth

import io.github.dobbylee.cherryk.presentation.account.AccountUserResponse
import org.junit.jupiter.api.Test
import org.springframework.core.io.ClassPathResource
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import kotlin.test.assertEquals

class AuthContractTest {
    private val objectMapper = jacksonObjectMapper()

    @Test
    fun `me response matches the shared TypeScript contract fixture`() {
        val fixture =
            ClassPathResource("api-v1.json").inputStream.use(objectMapper::readTree)
                .get("meResponse")
        val actual: JsonNode =
            objectMapper.valueToTree(
                MeResponse(
                    user =
                        AccountUserResponse(
                            id = "1",
                            displayName = "Cherry",
                            level = "beginner",
                            timeZone = "Europe/Paris",
                            onboardingRequired = false,
                        ),
                ),
            )

        assertEquals(fixture, actual)
    }
}
