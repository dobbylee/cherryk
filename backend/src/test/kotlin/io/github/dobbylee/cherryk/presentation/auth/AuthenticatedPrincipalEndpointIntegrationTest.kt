package io.github.dobbylee.cherryk.presentation.auth

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.auth.OidcIdentityProfile
import io.github.dobbylee.cherryk.application.auth.OidcIdentityResolver
import io.github.dobbylee.cherryk.presentation.ocr.OCR_IMAGE_FIELD_NAME
import io.github.dobbylee.cherryk.support.signedIn
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.http.MediaType
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.request.RequestPostProcessor
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID
import kotlin.test.assertEquals

/** Invalid bodies stop the AI and quiz writes right after authentication, so no provider is called. */
@SpringBootTest
@AutoConfigureMockMvc
class AuthenticatedPrincipalEndpointIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val identityResolver: OidcIdentityResolver,
) : PostgreSqlIntegrationTest() {
    private val subject = "principal-${UUID.randomUUID()}"
    private val userId =
        identityResolver
            .resolveOrCreate(OidcIdentityProfile(GOOGLE_ISSUER, subject, null, false, "Principal learner", null))
            .id

    @Test
    fun `every user endpoint accepts an application principal without OIDC claims`() {
        assertEquals(SIGNED_IN_STATUSES, statuses(signedIn(userId)))
    }

    @Test
    fun `every user endpoint still accepts a plain OIDC principal from an older session`() {
        assertEquals(
            SIGNED_IN_STATUSES,
            statuses(oidcLogin().idToken { it.issuer(GOOGLE_ISSUER).subject(subject) }),
        )
    }

    @Test
    fun `every user endpoint rejects a principal that identifies no application user`() {
        assertEquals(SIGNED_IN_STATUSES.mapValues { 401 }, statuses(oauth2Login()))
        assertEquals(SIGNED_IN_STATUSES.mapValues { 401 }, statuses(RequestPostProcessor { it }))
    }

    @Test
    fun `me returns exactly a null user unless an application user is signed in`() {
        mockMvc
            .perform(get("/api/v1/auth/me"))
            .andExpect(status().isOk)
            .andExpect(content().string("""{"user":null}"""))
        mockMvc
            .perform(get("/api/v1/auth/me").with(oauth2Login()))
            .andExpect(status().isOk)
            .andExpect(content().string("""{"user":null}"""))
        mockMvc
            .perform(get("/api/v1/auth/me").with(signedIn(userId)))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.user.id").value(userId.toString()))
    }

    private fun statuses(login: RequestPostProcessor): Map<String, Int> =
        mapOf(
            "recommend" to get("/api/v1/quizzes/recommend"),
            "attempt" to post("/api/v1/quizzes/attempt").contentType(MediaType.APPLICATION_JSON).content("{}"),
            "correction" to post("/api/v1/corrections").contentType(MediaType.APPLICATION_JSON).content("{}"),
            "ocr" to
                multipart("/api/v1/ocr/extract")
                    .file(MockMultipartFile(OCR_IMAGE_FIELD_NAME, "x.jpg", MediaType.IMAGE_JPEG_VALUE, byteArrayOf(1))),
            "rhythm" to get("/api/v1/learning/rhythm").param("timeZone", "UTC"),
        ).mapValues { (_, request) ->
            mockMvc
                .perform(request.with(login).with(csrf()))
                .andReturn()
                .response.status
        }
}

private val SIGNED_IN_STATUSES =
    mapOf("recommend" to 200, "attempt" to 400, "correction" to 400, "ocr" to 400, "rhythm" to 200)
