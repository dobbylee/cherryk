package io.github.dobbylee.cherryk.presentation.quiz

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.application.auth.GOOGLE_ISSUER
import io.github.dobbylee.cherryk.application.quiz.QuizCommandResult
import io.github.dobbylee.cherryk.application.quiz.QuizCommandStore
import io.github.dobbylee.cherryk.application.quiz.QuizCommandService
import io.github.dobbylee.cherryk.application.quiz.QuizDraftUpdate
import io.github.dobbylee.cherryk.application.quiz.QuizDraftProvider
import io.github.dobbylee.cherryk.application.quiz.QuizDraftProviderException
import io.github.dobbylee.cherryk.application.quiz.QuizDraftProviderInput
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.quiz.QuizChoiceContent
import io.github.dobbylee.cherryk.domain.quiz.QuizContent
import io.github.dobbylee.cherryk.domain.quiz.QuizRejectionReason
import io.github.dobbylee.cherryk.domain.quiz.QuizType
import io.github.dobbylee.cherryk.domain.quiz.classifyNewQuiz
import io.github.dobbylee.cherryk.domain.quiz.normalizeLearningTarget
import io.github.dobbylee.cherryk.domain.user.UserLevel
import io.github.dobbylee.cherryk.infrastructure.persistence.jpa.JpaQuizCommandStore
import org.hamcrest.Matchers.nullValue
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.MediaType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oidcLogin
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

@SpringBootTest(properties = ["cherryk.security.admin-emails=admin@example.com"])
@AutoConfigureMockMvc
@Import(AdminQuizEndpointTestConfiguration::class)
class AdminQuizEndpointIntegrationTest(
    @Autowired private val mockMvc: MockMvc,
    @Autowired private val provider: ControllableQuizDraftProvider,
    @Autowired private val commandStore: ControllableQuizCommandStore,
    @Autowired private val commands: QuizCommandService,
    @Autowired private val jdbcClient: JdbcClient,
) : PostgreSqlIntegrationTest() {
    private val objectMapper = jacksonObjectMapper()

    @BeforeEach
    fun resetProvider() {
        provider.reset()
        commandStore.reset()
    }

    @AfterEach
    fun deleteTestQuizzes() {
        jdbcClient
            .sql(
                """
                SELECT id
                FROM quiz_questions
                WHERE answer_explanation_en LIKE 'Admin endpoint test:%'
                ORDER BY id DESC
                """.trimIndent(),
            ).query(Long::class.java)
            .list()
            .forEach { id ->
                jdbcClient
                    .sql("DELETE FROM quiz_learning_targets WHERE quiz_question_id = :id")
                    .param("id", id)
                    .update()
                jdbcClient
                    .sql("DELETE FROM quiz_questions WHERE id = :id")
                    .param("id", id)
                    .update()
            }
    }

    @Test
    fun `admin generates persisted drafts with opaque string ids`() {
        val response =
            mockMvc
                .perform(
                    post(GENERATE_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(
                            """
                            {
                              "tag": "particle_object",
                              "difficulty": "beginner",
                              "count": 1.0,
                              "instruction": "  Use food vocabulary.  "
                            }
                            """.trimIndent(),
                        ).with(adminUser())
                        .with(csrf()),
                ).andExpect(status().isOk)
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.drafts[0].id").isString)
                .andExpect(jsonPath("$.drafts[0].tag").value("particle_object"))
                .andExpect(jsonPath("$.drafts[0].detailTag").value("particle_object"))
                .andExpect(jsonPath("$.drafts[0].errorPattern").doesNotExist())
                .andExpect(jsonPath("$.drafts[0].difficulty").value("beginner"))
                .andExpect(jsonPath("$.drafts[0].choices.length()").value(4))
                .andExpect(jsonPath("$.drafts[0].choices[1].isCorrect").value(true))
                .andReturn()
                .response

        val draftId =
            objectMapper
                .readTree(response.contentAsString)
                .get("drafts")
                .get(0)
                .get("id")
                .stringValue()
        assertTrue(draftId.all(Char::isDigit))
        assertEquals("Use food vocabulary.", provider.lastInput?.instruction)
        assertEquals(
            StoredQuiz(status = "draft", sentenceKo = provider.result.single().sentenceKo),
            findQuiz(draftId.toLong()),
        )
        assertEquals(4, choiceCount(draftId.toLong()))
        assertEquals(1, provider.callCount)
    }

    @Test
    fun `admin generates vocabulary drafts without a Korean sentence`() {
        provider.result =
            listOf(
                QuizContent(
                    tag = GrammarTag.WORD_CHOICE,
                    difficulty = UserLevel.BEGINNER,
                    questionEn = "A place where people can borrow books.",
                    sentenceKo = null,
                    choices =
                        listOf(
                            QuizChoiceContent("도서관", true, 0),
                            QuizChoiceContent("병원", false, 1),
                            QuizChoiceContent("학교", false, 2),
                            QuizChoiceContent("시장", false, 3),
                        ),
                    answerExplanationEn = "Admin endpoint test: 도서관 means library.",
                    quizType = QuizType.VOCABULARY,
                ),
            )

        mockMvc
            .perform(
                post(GENERATE_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {
                          "quizType": "vocabulary",
                          "tag": "word_choice",
                          "difficulty": "beginner",
                          "count": 1
                        }
                        """.trimIndent(),
                    ).with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isOk)
            .andExpect(jsonPath("$.drafts[0].quizType").value("vocabulary"))
            .andExpect(jsonPath("$.drafts[0].detailTag").value("word_meaning"))
            .andExpect(jsonPath("$.drafts[0].questionEn").value("A place where people can borrow books."))
            .andExpect(jsonPath("$.drafts[0].sentenceKo").value(nullValue()))
            .andExpect(jsonPath("$.drafts[0].choices[0].text").value("도서관"))

        assertEquals(QuizType.VOCABULARY, provider.lastInput?.quizType)
        assertEquals(GrammarTag.WORD_CHOICE, provider.lastInput?.tag)
        assertEquals(listOf("도서관"), provider.lastInput?.vocabularyTargets)
    }

    @Test
    fun `vocabulary generation consumes distinct pool targets and does not reuse a rejection`() {
        provider.resultFactory = ::vocabularyContents
        val generatedTargets = mutableListOf<String>()
        try {
            val firstResponse =
                mockMvc
                    .perform(vocabularyGenerateRequest(count = 2))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.drafts.length()").value(2))
                    .andReturn()
                    .response
            val firstDrafts = objectMapper.readTree(firstResponse.contentAsString).get("drafts")
            val firstIds = firstDrafts.toList().map { it.get("id").stringValue() }
            val firstTargets = firstDrafts.toList().map(::correctAnswer)
            generatedTargets += firstTargets

            mockMvc
                .perform(
                    delete("$ADMIN_QUIZ_PATH/${firstIds.first()}")
                        .with(adminUser())
                        .with(csrf()),
                ).andExpect(status().isOk)

            val secondResponse =
                mockMvc
                    .perform(vocabularyGenerateRequest(count = 2))
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.drafts.length()").value(2))
                    .andReturn()
                    .response
            val secondDrafts = objectMapper.readTree(secondResponse.contentAsString).get("drafts")
            val secondTargets = secondDrafts.toList().map(::correctAnswer)
            generatedTargets += secondTargets

            assertEquals(4, (firstTargets + secondTargets).toSet().size)
            assertTrue(firstTargets.first() !in secondTargets)
        } finally {
            generatedTargets.forEach { target ->
                jdbcClient
                    .sql(
                        """
                        DELETE FROM quiz_learning_targets
                        WHERE quiz_type = 'vocabulary'
                          AND tag = 'word_choice'
                          AND target_key = :target
                        """.trimIndent(),
                    ).param("target", target)
                    .update()
            }
        }
    }

    @Test
    fun `admin authentication and CSRF are required before generation`() {
        mockMvc
            .perform(
                post(GENERATE_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(validGenerateRequest())
                    .with(csrf()),
            ).andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.error.code").value("unauthorized"))

        mockMvc
            .perform(
                post(GENERATE_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(validGenerateRequest())
                    .with(adminUser(email = "learner@example.com"))
                    .with(csrf()),
            ).andExpect(status().isForbidden)
            .andExpect(jsonPath("$.error.code").value("forbidden"))

        mockMvc
            .perform(
                post(GENERATE_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(validGenerateRequest())
                    .with(adminUser()),
            ).andExpect(status().isForbidden)
            .andExpect(jsonPath("$.error.code").value("forbidden"))

        assertEquals(0, provider.callCount)
    }

    @Test
    fun `tag counts require an authorized admin account`() {
        mockMvc
            .perform(get(TAG_COUNTS_PATH))
            .andExpect(status().isUnauthorized)
            .andExpect(jsonPath("$.error.code").value("unauthorized"))

        mockMvc
            .perform(get(TAG_COUNTS_PATH).with(adminUser(email = "learner@example.com")))
            .andExpect(status().isForbidden)
            .andExpect(jsonPath("$.error.code").value("forbidden"))
    }

    @Test
    fun `admin tag counts include every tag and exclude retired quiz history`() {
        val baselineDrafts = activeQuizCount(GrammarTag.PARTICLE_OBJECT, "draft")
        val baselineApproved = activeQuizCount(GrammarTag.PARTICLE_OBJECT, "approved")

        commands.createDraft(content("count-draft-${UUID.randomUUID()}"), NOW)

        val approved = commands.createDraft(content("count-approved-${UUID.randomUUID()}"), NOW.plusSeconds(1))
        commands.approveDraft(approved.quizId, NOW.plusSeconds(2))

        val original = commands.createDraft(content("count-revision-${UUID.randomUUID()}"), NOW.plusSeconds(3))
        commands.approveDraft(original.quizId, NOW.plusSeconds(4))
        val revision =
            assertIs<QuizCommandResult.Success>(
                commands.createRevision(original.quizId, NOW.plusSeconds(5)),
            )
        commands.approveDraft(revision.quizId, NOW.plusSeconds(6))

        val response =
            mockMvc
                .perform(get(TAG_COUNTS_PATH).with(adminUser()))
                .andExpect(status().isOk)
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn()
                .response

        val tagCounts = objectMapper.readTree(response.contentAsString).get("tagCounts").toList()
        assertEquals(
            GrammarTag.entries.map(GrammarTag::databaseValue),
            tagCounts.map { count -> count.get("tag").stringValue() },
        )
        val particleObjectCount =
            tagCounts.single { count -> count.get("tag").stringValue() == "particle_object" }
        assertEquals(baselineDrafts + 1, particleObjectCount.get("draftCount").longValue())
        assertEquals(baselineApproved + 2, particleObjectCount.get("approvedCount").longValue())
        assertEquals(
            baselineDrafts + baselineApproved + 3,
            particleObjectCount.get("totalCount").longValue(),
        )
        val spacingCount = tagCounts.single { count -> count.get("tag").stringValue() == "spacing" }
        assertEquals(activeQuizCount(GrammarTag.SPACING, "draft"), spacingCount.get("draftCount").longValue())
        assertEquals(activeQuizCount(GrammarTag.SPACING, "approved"), spacingCount.get("approvedCount").longValue())
    }

    @Test
    fun `malformed and invalid admin requests preserve public errors`() {
        mockMvc
            .perform(
                post(GENERATE_PATH)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{")
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error.message").value("Request body must be JSON."))

        mockMvc
            .perform(
                post(GENERATE_PATH)
                    .contentType(MediaType.TEXT_PLAIN)
                    .content(validGenerateRequest())
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error.message").value("Request body must be JSON."))

        listOf(
            """{"tag":"future","difficulty":"beginner","count":1}""",
            """{"tag":"particle_object","difficulty":"advanced","count":1}""",
            """{"tag":"particle_object","difficulty":"beginner","count":"1"}""",
            """{"tag":"particle_object","difficulty":"beginner","count":1.5}""",
            """{"tag":"particle_object","difficulty":"beginner","count":0}""",
            """{"tag":"particle_object","difficulty":"beginner","count":1,"instruction":42}""",
            """{"tag":"particle_object","difficulty":"beginner","count":1,"instruction":"${"x".repeat(1001)}"}""",
            """{"difficulty":"beginner","count":1}""",
            """{"errorPattern":"omission","difficulty":"beginner","count":1}""",
            """{"tag":"particle_object","errorPattern":"omission","difficulty":"beginner","count":1}""",
            """{"tag":"spacing","detailTag":"word_meaning","difficulty":"beginner","count":1}""",
            """{"detailTag":"future","difficulty":"beginner","count":1}""",
            """{"tag":"particle_object","detailTag":null,"difficulty":"beginner","count":1}""",
            """{"detailTag":"word_meaning","errorPattern":"future","difficulty":"beginner","count":1}""",
            """{"quizType":"vocabulary","detailTag":"spelling","difficulty":"beginner","count":1}""",
            "[]",
        ).forEach { request ->
            mockMvc
                .perform(
                    post(GENERATE_PATH)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request)
                        .with(adminUser())
                        .with(csrf()),
                ).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.error.code").value("invalid_request"))
                .andExpect(jsonPath("$.error.message").value("Quiz draft request is invalid."))
        }

        mockMvc
            .perform(
                patch("$ADMIN_QUIZ_PATH/not-an-id")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"status":"approved"}""")
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error.message").value("Quiz id is invalid."))

        listOf(
            "{}",
            """{"status":"retired"}""",
            """{"questionEn":42}""",
            invalidChoices(),
            """{"choices":[]}""",
            """{"detailTag":null}""",
            """{"detailTag":"future"}""",
            """{"detailTag":"spacing","errorPattern":null}""",
        ).forEach { request ->
            mockMvc
                .perform(
                    patch("$ADMIN_QUIZ_PATH/1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request)
                        .with(adminUser())
                        .with(csrf()),
                ).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.error.message").value("Quiz update request is invalid."))
        }

        assertEquals(0, provider.callCount)
    }

    @Test
    fun `invalid provider output is distinguished while provider details stay hidden`() {
        provider.failure =
            QuizDraftProviderException(
                code = "invalid_response",
                message = "Schema detail.",
            )
        mockMvc
            .perform(generateRequest())
            .andExpect(status().isBadGateway)
            .andExpect(jsonPath("$.error.code").value("invalid_ai_output"))
            .andExpect(jsonPath("$.error.message").value("AI quiz draft output is invalid."))

        provider.failure =
            QuizDraftProviderException(
                code = "timeout",
                message = "Secret timeout detail.",
                retryable = true,
            )
        mockMvc
            .perform(generateRequest())
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.error.code").value("server_error"))
            .andExpect(
                jsonPath("$.error.message")
                    .value("Quiz draft generation is unavailable."),
            )
    }

    @Test
    fun `vocabulary target claims are released when provider generation fails`() {
        provider.failure =
            QuizDraftProviderException(
                code = "invalid_response",
                message = "Invalid vocabulary output.",
            )

        mockMvc
            .perform(vocabularyGenerateRequest(count = 2))
            .andExpect(status().isBadGateway)
            .andExpect(jsonPath("$.error.code").value("invalid_ai_output"))

        assertEquals(
            0,
            jdbcClient
                .sql(
                    """
                    SELECT count(*)
                    FROM vocabulary_targets
                    WHERE reservation_key IS NOT NULL
                       OR reserved_at IS NOT NULL
                    """.trimIndent(),
                ).query(Int::class.java)
                .single(),
        )
    }

    @Test
    fun `duplicate generated drafts are skipped`() {
        mockMvc.perform(generateRequest()).andExpect(status().isOk)
        mockMvc
            .perform(generateRequest())
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.drafts.length()").value(0))

        assertEquals(4, provider.callCount)
        assertTrue(provider.lastInput?.avoidLearningTargets?.isNotEmpty() == true)
        assertEquals(
            1,
            jdbcClient
                .sql(
                    """
                    SELECT count(*)
                    FROM quiz_questions
                    WHERE answer_explanation_en = :explanation
                    """.trimIndent(),
                ).param("explanation", provider.result.single().answerExplanationEn)
                .query(Int::class.java)
                .single(),
        )
    }

    @Test
    fun `repeated honorific answers are skipped and regenerated`() {
        val marker = UUID.randomUUID().toString()
        provider.resultFactory = { input ->
            val answers =
                if (provider.callCount == 1) {
                    listOf("세요", " 세요", "세요 ").take(input.count)
                } else {
                    listOf("주무세요", "계세요").take(input.count)
                }
            answers.mapIndexed { index, answer ->
                honorificContent("$marker-${provider.callCount}-$index", answer)
            }
        }

        val response =
            mockMvc
                .perform(grammarGenerateRequest(tag = "honorific", count = 3))
                .andExpect(status().isOk)
                .andExpect(jsonPath("$.drafts.length()").value(3))
                .andReturn()
                .response

        val answers =
            objectMapper
                .readTree(response.contentAsString)
                .get("drafts")
                .toList()
                .map(::correctAnswer)
        assertEquals(3, answers.map(::normalizeLearningTarget).toSet().size)
        assertEquals(2, provider.callCount)
    }

    @Test
    fun `spacing generation rejects a correct stem or changed nonspacing text`() {
        listOf(
            spacingContent(
                sentenceKo = "저는 학교에 가요.",
                correctAnswer = "저는 학교에 가요.",
            ),
            spacingContent(
                sentenceKo = "저는학교에와요.",
                correctAnswer = "저는 학교에 가요.",
            ),
        ).forEach { invalidContent ->
            provider.result = listOf(invalidContent)

            mockMvc
                .perform(grammarGenerateRequest(tag = "spacing", count = 1))
                .andExpect(status().isBadGateway)
                .andExpect(jsonPath("$.error.code").value("invalid_ai_output"))
        }
    }

    @Test
    fun `spacing generation accepts an incorrectly spaced version of the answer`() {
        provider.result =
            listOf(
                spacingContent(
                    sentenceKo = "저는학교에 가요.",
                    correctAnswer = "저는 학교에 가요.",
                ),
            )

        mockMvc
            .perform(grammarGenerateRequest(tag = "spacing", count = 1))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.drafts[0].sentenceKo").value("저는학교에 가요."))
            .andExpect(jsonPath("$.drafts[0].choices[0].text").value("저는 학교에 가요."))
    }

    @Test
    fun `nonduplicate failure rolls back every draft in the generated batch`() {
        val marker = UUID.randomUUID().toString()
        provider.result =
            listOf(
                content("batch-first-$marker"),
                content("batch-second-$marker"),
            )
        commandStore.failOnCreateAttempt = 2

        mockMvc
            .perform(generateRequest(count = 2))
            .andExpect(status().isInternalServerError)
            .andExpect(jsonPath("$.error.code").value("server_error"))

        assertEquals(
            0,
            jdbcClient
                .sql(
                    """
                    SELECT count(*)
                    FROM quiz_questions
                    WHERE answer_explanation_en IN (:first, :second)
                    """.trimIndent(),
                ).param("first", provider.result[0].answerExplanationEn)
                .param("second", provider.result[1].answerExplanationEn)
                .query(Int::class.java)
                .single(),
        )
    }

    @Test
    fun `admin edits and approves a draft in one request then cannot mutate it`() {
        val draftId = generateDraftId()

        mockMvc
            .perform(
                patch("$ADMIN_QUIZ_PATH/$draftId")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(validUpdateRequest(status = "approved"))
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isOk)
            .andExpect(jsonPath("$.quiz.id").value(draftId.toString()))
            .andExpect(jsonPath("$.quiz.status").value("approved"))

        assertEquals(
            StoredQuiz(status = "approved", sentenceKo = "저는 빵( ) 먹어요."),
            findQuiz(draftId),
        )
        assertEquals(
            listOf("은", "을", "에", "이"),
            choiceTexts(draftId),
        )

        mockMvc
            .perform(
                patch("$ADMIN_QUIZ_PATH/$draftId")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("""{"sentenceKo":"바뀌면 안 돼요."}""")
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isConflict)
            .andExpect(jsonPath("$.error.code").value("quiz_not_editable"))

        mockMvc
            .perform(
                delete("$ADMIN_QUIZ_PATH/$draftId")
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error.code").value("quiz_not_found"))
    }

    @Test
    fun `admin rejection retains the draft without a reason and blocks later mutation`() {
        val draftId = generateDraftId()

        mockMvc
            .perform(
                delete("$ADMIN_QUIZ_PATH/$draftId")
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isOk)
            .andExpect(jsonPath("$.deletedQuizId").value(draftId.toString()))

        assertEquals(1, quizCount(draftId))
        assertEquals(4, choiceCount(draftId))
        assertEquals(StoredRejection(status = "rejected", reason = null, hasRejectedAt = true), findRejection(draftId))

        mockMvc
            .perform(
                patch("$ADMIN_QUIZ_PATH/$draftId")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(validUpdateRequest(status = "approved"))
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isConflict)
            .andExpect(jsonPath("$.error.code").value("quiz_not_editable"))

        mockMvc
            .perform(
                delete("$ADMIN_QUIZ_PATH/$draftId?reason=other")
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isNotFound)
            .andExpect(jsonPath("$.error.code").value("quiz_not_found"))

        assertEquals(StoredRejection(status = "rejected", reason = null, hasRejectedAt = true), findRejection(draftId))
    }

    @Test
    fun `admin rejection records a fixed reason code`() {
        QuizRejectionReason.entries.forEach { reason ->
            provider.reset()
            val draftId = generateDraftId()

            mockMvc
                .perform(
                    delete("$ADMIN_QUIZ_PATH/$draftId?reason=${reason.databaseValue}")
                        .with(adminUser())
                        .with(csrf()),
                ).andExpect(status().isOk)
                .andExpect(jsonPath("$.deletedQuizId").value(draftId.toString()))

            assertEquals(
                StoredRejection(status = "rejected", reason = reason.databaseValue, hasRejectedAt = true),
                findRejection(draftId),
            )
        }
    }

    @Test
    fun `invalid rejection reasons are refused before changing the draft`() {
        val draftId = generateDraftId()

        listOf("", "WRONG_ANSWER", "free text", "wrong_answer,other").forEach { reason ->
            mockMvc
                .perform(
                    delete("$ADMIN_QUIZ_PATH/$draftId")
                        .param("reason", reason)
                        .with(adminUser())
                        .with(csrf()),
                ).andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.error.code").value("invalid_request"))
                .andExpect(jsonPath("$.error.message").value("Quiz rejection reason is invalid."))
        }
        mockMvc
            .perform(
                delete("$ADMIN_QUIZ_PATH/$draftId")
                    .param("reason", "wrong_answer", "other")
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error.code").value("invalid_request"))

        assertEquals(StoredRejection(status = "draft", reason = null, hasRejectedAt = false), findRejection(draftId))
    }

    @Test
    fun `rejected drafts are excluded from admin tag counts`() {
        val baselineDrafts = activeQuizCount(GrammarTag.PARTICLE_OBJECT, "draft")
        val baselineApproved = activeQuizCount(GrammarTag.PARTICLE_OBJECT, "approved")
        val draftId = generateDraftId()

        mockMvc
            .perform(
                delete("$ADMIN_QUIZ_PATH/$draftId?reason=unnatural")
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isOk)

        val response =
            mockMvc
                .perform(get(TAG_COUNTS_PATH).with(adminUser()))
                .andExpect(status().isOk)
                .andReturn()
                .response
        val particleObjectCount =
            objectMapper
                .readTree(response.contentAsString)
                .get("tagCounts")
                .toList()
                .single { count -> count.get("tag").stringValue() == "particle_object" }
        assertEquals(baselineDrafts, particleObjectCount.get("draftCount").longValue())
        assertEquals(baselineApproved, particleObjectCount.get("approvedCount").longValue())
        assertEquals(baselineDrafts + baselineApproved, particleObjectCount.get("totalCount").longValue())
    }

    @Test
    fun `failed edit and approval rolls back both changes and retirement`() {
        val originalContent = content("original-${UUID.randomUUID()}")
        val duplicateContent = content("duplicate-${UUID.randomUUID()}")
        val original = commands.createDraft(originalContent, NOW)
        commands.approveDraft(original.quizId, NOW.plusSeconds(1))
        val duplicate = commands.createDraft(duplicateContent, NOW.plusSeconds(2))
        commands.approveDraft(duplicate.quizId, NOW.plusSeconds(3))
        val revision =
            assertIs<QuizCommandResult.Success>(
                commands.createRevision(original.quizId, NOW.plusSeconds(4)),
            )

        mockMvc
            .perform(
                patch("$ADMIN_QUIZ_PATH/${revision.quizId}")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(updateRequestFor(duplicateContent, status = "approved"))
                    .with(adminUser())
                    .with(csrf()),
            ).andExpect(status().isConflict)
            .andExpect(jsonPath("$.error.code").value("quiz_duplicate"))

        assertEquals("approved", findQuiz(original.quizId).status)
        assertEquals("draft", findQuiz(revision.quizId).status)
        assertEquals(originalContent.sentenceKo, findQuiz(revision.quizId).sentenceKo)
    }

    @Test
    fun `a detail tag drives generation and the server stores the derived v1 tag`() {
        listOf(
            Triple("word_collocation", "omission", "missing_word"),
            Triple("particle_other", null, "particle_topic"),
            Triple("spelling", "misformation", "word_choice"),
        ).forEach { (detailTag, errorPattern, tag) ->
            provider.reset()
            provider.result = provider.result.map { it.copy(tag = GrammarTag.fromDatabase(tag)) }
            val response =
                mockMvc
                    .perform(
                        post(GENERATE_PATH)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(
                                objectMapper.writeValueAsString(
                                    listOfNotNull(
                                        "detailTag" to detailTag,
                                        errorPattern?.let { "errorPattern" to it },
                                        "difficulty" to "beginner",
                                        "count" to 1,
                                    ).toMap(),
                                ),
                            ).with(adminUser())
                            .with(csrf()),
                    ).andExpect(status().isOk)
                    .andExpect(jsonPath("$.drafts[0].tag").value(tag))
                    .andExpect(jsonPath("$.drafts[0].detailTag").value(detailTag))
                    .andReturn()
                    .response
            val draft = objectMapper.readTree(response.contentAsString).get("drafts").get(0)
            assertEquals(errorPattern, draft.get("errorPattern")?.stringValue())
            assertEquals(detailTag, provider.lastInput?.detailTag?.databaseValue)
            assertEquals(errorPattern, provider.lastInput?.errorPattern?.databaseValue)
            assertEquals(tag, provider.lastInput?.tag?.databaseValue)
            assertEquals(
                listOf(tag, DetailTag.fromDatabase(detailTag).category.databaseValue, detailTag, errorPattern),
                storedClassification(draft.get("id").stringValue().toLong()),
            )
        }
    }

    @Test
    fun `an admin tab that knows only v1 tags saves and approves without losing the detail tag`() {
        val draftId = generateDraftId()
        patchQuiz(draftId, """{"detailTag":"particle_object","errorPattern":"addition"}""")
            .andExpect(status().isOk)

        patchQuiz(draftId, validUpdateRequest()).andExpect(status().isOk)
        patchQuiz(draftId, validUpdateRequest(status = "approved")).andExpect(status().isOk)

        assertEquals("approved", findQuiz(draftId).status)
        assertEquals(
            listOf("particle_object", "particles", "particle_object", "addition"),
            storedClassification(draftId),
        )
    }

    @Test
    fun `an update with an invalid classification is a client error`() {
        val draftId = generateDraftId()
        val before = storedClassification(draftId)

        patchQuiz(draftId, """{"tag":"honorific","detailTag":"spacing","status":"approved"}""")
            .andExpect(status().isBadRequest)
            .andExpect(jsonPath("$.error.code").value("invalid_request"))
            .andExpect(jsonPath("$.error.message").value("Quiz classification is invalid."))

        assertEquals("draft", findQuiz(draftId).status)
        assertEquals(before, storedClassification(draftId))
    }

    @Test
    fun `unclassified quizzes are listed oldest first in pages with a derived category`() {
        // Two rows share created_at, and the third is older but has the highest id.
        val ids =
            listOf(5L, 5L, 1L).map { seconds ->
                approvedQuiz(GrammarTag.VERB_CONJUGATION, NOW.plusSeconds(seconds))
            }
        val expected = listOf(ids[2], ids[0], ids[1])
        jdbcClient
            .sql("UPDATE quiz_questions SET category_code = NULL WHERE id = :id")
            .param("id", ids[2])
            .update()
        val classified = approvedQuiz(GrammarTag.PARTICLE_OBJECT, NOW)
        val draft = commands.createDraft(content("draft-${UUID.randomUUID()}").copy(tag = GrammarTag.HONORIFIC), NOW).quizId

        val listed = mutableListOf<Long>()
        var cursor: String? = null
        do {
            val request = get(UNCLASSIFIED_PATH).param("limit", "1").with(adminUser())
            cursor?.let { request.param("cursor", it) }
            val body =
                mockMvc
                    .perform(request)
                    .andExpect(status().isOk)
                    .andExpect(jsonPath("$.quizzes.length()").value(1))
                    .andReturn()
                    .response
                    .contentAsString
            val page = objectMapper.readTree(body)
            val quiz = page.get("quizzes").get(0)
            listed += quiz.get("id").stringValue().toLong()
            if (listed.last() in ids) {
                assertEquals("verb_conjugation", quiz.get("tag").stringValue())
                assertEquals("verb_endings", quiz.get("category").stringValue())
                assertEquals(4, quiz.get("choices").size())
            }
            cursor = page.get("nextCursor").takeUnless { it.isNull }?.stringValue()
        } while (cursor != null)

        assertEquals(expected, listed.filter { it in ids })
        assertEquals(listed.distinct(), listed)
        assertTrue(classified !in listed && draft !in listed)
    }

    @Test
    fun `filling a classification reports conflicts and invalid values`() {
        val id = approvedQuiz(GrammarTag.VERB_CONJUGATION, NOW)
        listOf(
            "[]",
            "{}",
            """{"detailTag":null}""",
            """{"detailTag":"future"}""",
            """{"detailTag":"ending_tense","errorPattern":null}""",
            """{"detailTag":"word_meaning"}""",
        ).forEach { request ->
            patchQuiz(id, request, "/classification")
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.error.code").value("invalid_request"))
        }

        patchQuiz(id, """{"detailTag":"ending_tense","errorPattern":"misformation"}""", "/classification")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.quiz.id").value(id.toString()))
            .andExpect(jsonPath("$.quiz.category").value("verb_endings"))
            .andExpect(jsonPath("$.quiz.detailTag").value("ending_tense"))
            .andExpect(jsonPath("$.quiz.errorPattern").value("misformation"))
        patchQuiz(id, """{"detailTag":"ending_final"}""", "/classification")
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error.code").value("classification_already_set"))
        assertEquals(
            listOf("verb_conjugation", "verb_endings", "ending_tense", "misformation"),
            storedClassification(id),
        )

        patchQuiz(generateDraftId(), """{"detailTag":"particle_object"}""", "/classification")
            .andExpect(status().isConflict)
            .andExpect(jsonPath("$.error.code").value("quiz_not_approved"))
        patchQuiz(Long.MAX_VALUE, """{"detailTag":"ending_final"}""", "/classification")
            .andExpect(status().isNotFound)
        listOf("limit=0", "limit=51", "limit=x", "cursor=%25", "cursor=bm9wZQ").forEach { query ->
            mockMvc
                .perform(get(java.net.URI.create("$UNCLASSIFIED_PATH?$query")).with(adminUser()))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("$.error.code").value("invalid_request"))
        }
    }

    @Test
    fun `classification endpoints require an admin and CSRF`() {
        val id = approvedQuiz(GrammarTag.VERB_CONJUGATION, NOW)
        val fill = {
            patch("$ADMIN_QUIZ_PATH/$id/classification")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""{"detailTag":"ending_tense"}""")
        }

        mockMvc.perform(get(UNCLASSIFIED_PATH)).andExpect(status().isUnauthorized)
        mockMvc
            .perform(get(UNCLASSIFIED_PATH).with(adminUser(email = "learner@example.com")))
            .andExpect(status().isForbidden)
        mockMvc.perform(fill().with(csrf())).andExpect(status().isUnauthorized)
        mockMvc
            .perform(fill().with(adminUser(email = "learner@example.com")).with(csrf()))
            .andExpect(status().isForbidden)
        mockMvc.perform(fill().with(adminUser())).andExpect(status().isForbidden)

        assertEquals(
            listOf("verb_conjugation", "verb_endings", null, null),
            storedClassification(id),
        )
    }

    private fun approvedQuiz(
        tag: GrammarTag,
        createdAt: Instant,
    ): Long {
        val classification = classifyNewQuiz(QuizType.GRAMMAR, tag, null, null)
        val id =
            commands
                .createDraft(
                    content("classify-${UUID.randomUUID()}").copy(
                        tag = tag,
                        detailTag = classification.detailTag,
                        errorPattern = classification.errorPattern,
                    ),
                    createdAt,
                ).quizId
        commands.approveDraft(id, createdAt.plusSeconds(60))
        return id
    }

    private fun patchQuiz(
        id: Long,
        body: String,
        suffix: String = "",
    ) = mockMvc.perform(
        patch("$ADMIN_QUIZ_PATH/$id$suffix")
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
            .with(adminUser())
            .with(csrf()),
    )

    private fun storedClassification(id: Long): List<String?> =
        jdbcClient
            .sql("SELECT tag, category_code, detail_tag, error_pattern FROM quiz_questions WHERE id = :id")
            .param("id", id)
            .query { resultSet, _ -> (1..4).map(resultSet::getString) }
            .single()

    private fun generateDraftId(): Long {
        val response =
            mockMvc
                .perform(generateRequest())
                .andExpect(status().isOk)
                .andReturn()
                .response
        return objectMapper
            .readTree(response.contentAsString)
            .get("drafts")
            .get(0)
            .get("id")
            .stringValue()
            .toLong()
    }

    private fun generateRequest(count: Int = 1) =
        post(GENERATE_PATH)
            .contentType(MediaType.APPLICATION_JSON)
            .content(validGenerateRequest(count))
            .with(adminUser())
            .with(csrf())

    private fun vocabularyGenerateRequest(count: Int) =
        post(GENERATE_PATH)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                """
                {
                  "quizType": "vocabulary",
                  "tag": "word_choice",
                  "difficulty": "beginner",
                  "count": $count
                }
                """.trimIndent(),
            ).with(adminUser())
            .with(csrf())

    private fun grammarGenerateRequest(
        tag: String,
        count: Int,
    ) =
        post(GENERATE_PATH)
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                """
                {
                  "tag": "$tag",
                  "difficulty": "beginner",
                  "count": $count
                }
                """.trimIndent(),
            ).with(adminUser())
            .with(csrf())

    private fun adminUser(email: String = "admin@example.com") =
        oidcLogin().idToken { token ->
            token
                .issuer(GOOGLE_ISSUER)
                .subject("admin-subject")
                .claim("email", email)
                .claim("email_verified", true)
        }

    private fun validGenerateRequest(count: Int = 1) =
        """
        {
          "tag": "particle_object",
          "difficulty": "beginner",
          "count": $count
        }
        """.trimIndent()

    private fun validUpdateRequest(status: String? = null) =
        """
        {
          "tag": "particle_object",
          "difficulty": "beginner",
          "questionEn": "Choose the correct particle.",
          "sentenceKo": "저는 빵( ) 먹어요.",
          "choices": [
            {"text":"은","isCorrect":false,"sortOrder":0.0},
            {"text":"을","isCorrect":true,"sortOrder":1},
            {"text":"에","isCorrect":false,"sortOrder":2},
            {"text":"이","isCorrect":false,"sortOrder":3}
          ],
          "answerExplanationEn": "Admin endpoint test: Use 을."
          ${status?.let { ""","status":"$it"""" } ?: ""}
        }
        """.trimIndent()

    private fun invalidChoices() =
        """
        {
          "choices": [
            {"text":"은","isCorrect":false,"sortOrder":0},
            {"text":"을","isCorrect":true,"sortOrder":1},
            {"text":"에","isCorrect":true,"sortOrder":2},
            {"text":"이","isCorrect":false,"sortOrder":3}
          ]
        }
        """.trimIndent()

    private fun updateRequestFor(
        content: QuizContent,
        status: String,
    ) =
        objectMapper.writeValueAsString(
            mapOf(
                "tag" to content.tag.databaseValue,
                "difficulty" to content.difficulty.databaseValue,
                "questionEn" to content.questionEn,
                "sentenceKo" to content.sentenceKo,
                "choices" to
                    content.choices.map { choice ->
                        mapOf(
                            "text" to choice.text,
                            "isCorrect" to choice.correct,
                            "sortOrder" to choice.sortOrder,
                        )
                    },
                "answerExplanationEn" to content.answerExplanationEn,
                "status" to status,
            ),
        )

    private fun findQuiz(id: Long): StoredQuiz =
        jdbcClient
            .sql("SELECT status, sentence_ko FROM quiz_questions WHERE id = :id")
            .param("id", id)
            .query { resultSet, _ ->
                StoredQuiz(
                    status = resultSet.getString("status"),
                    sentenceKo = resultSet.getString("sentence_ko"),
                )
            }.single()

    private fun findRejection(id: Long): StoredRejection =
        jdbcClient
            .sql("SELECT status, rejection_reason, rejected_at FROM quiz_questions WHERE id = :id")
            .param("id", id)
            .query { resultSet, _ ->
                StoredRejection(
                    status = resultSet.getString("status"),
                    reason = resultSet.getString("rejection_reason"),
                    hasRejectedAt = resultSet.getObject("rejected_at") != null,
                )
            }.single()

    private fun choiceCount(id: Long): Int =
        jdbcClient
            .sql("SELECT count(*) FROM quiz_choices WHERE quiz_question_id = :id")
            .param("id", id)
            .query(Int::class.java)
            .single()

    private fun choiceTexts(id: Long): List<String> =
        jdbcClient
            .sql(
                """
                SELECT choice_text
                FROM quiz_choices
                WHERE quiz_question_id = :id
                ORDER BY sort_order
                """.trimIndent(),
            ).param("id", id)
            .query(String::class.java)
            .list()
            .filterNotNull()

    private fun quizCount(id: Long): Int =
        jdbcClient
            .sql("SELECT count(*) FROM quiz_questions WHERE id = :id")
            .param("id", id)
            .query(Int::class.java)
            .single()

    private fun activeQuizCount(
        tag: GrammarTag,
        status: String,
    ): Long =
        jdbcClient
            .sql(
                """
                SELECT count(*)
                FROM quiz_questions
                WHERE tag = :tag
                  AND status = :status
                """.trimIndent(),
            ).param("tag", tag.databaseValue)
            .param("status", status)
            .query(Long::class.java)
            .single()

    private fun content(marker: String) =
        QuizContent(
            tag = GrammarTag.PARTICLE_OBJECT,
            difficulty = UserLevel.BEGINNER,
            questionEn = "Admin endpoint question.",
            sentenceKo = "저는 $marker( ) 먹어요.",
            choices =
                listOf(
                    QuizChoiceContent("은-$marker", false, 0),
                    QuizChoiceContent("을-$marker", true, 1),
                    QuizChoiceContent("에-$marker", false, 2),
                    QuizChoiceContent("이-$marker", false, 3),
                ),
            answerExplanationEn = "Admin endpoint test: $marker",
        )

    private fun honorificContent(
        marker: String,
        correctAnswer: String,
    ) =
        QuizContent(
            tag = GrammarTag.HONORIFIC,
            difficulty = UserLevel.BEGINNER,
            questionEn = "Choose the correct honorific form.",
            sentenceKo = "어르신 $marker ( ).",
            choices =
                listOf(
                    QuizChoiceContent(correctAnswer, true, 0),
                    QuizChoiceContent("먹어요-$marker", false, 1),
                    QuizChoiceContent("자요-$marker", false, 2),
                    QuizChoiceContent("있어요-$marker", false, 3),
                ),
            answerExplanationEn = "Admin endpoint test: honorific $marker",
        )

    private fun spacingContent(
        sentenceKo: String,
        correctAnswer: String,
    ) =
        QuizContent(
            tag = GrammarTag.SPACING,
            difficulty = UserLevel.BEGINNER,
            questionEn = "Choose the correctly spaced sentence.",
            sentenceKo = sentenceKo,
            choices =
                listOf(
                    QuizChoiceContent(correctAnswer, true, 0),
                    QuizChoiceContent("저는학교에 가요.", false, 1),
                    QuizChoiceContent("저는 학교에가요.", false, 2),
                    QuizChoiceContent("저는학교에가요.", false, 3),
                ),
            answerExplanationEn = "Admin endpoint test: spacing $sentenceKo",
        )

    private fun vocabularyContents(input: QuizDraftProviderInput): List<QuizContent> =
        input.vocabularyTargets.map { target ->
            QuizContent(
                tag = GrammarTag.WORD_CHOICE,
                difficulty = input.difficulty,
                questionEn = "An English definition for the selected Korean word.",
                sentenceKo = null,
                choices =
                    listOf(
                        QuizChoiceContent(target, true, 0),
                        QuizChoiceContent("하늘", false, 1),
                        QuizChoiceContent("바다", false, 2),
                        QuizChoiceContent("산", false, 3),
                    ),
                answerExplanationEn = "Admin endpoint test: vocabulary $target",
                quizType = QuizType.VOCABULARY,
            )
        }

    private fun correctAnswer(draft: tools.jackson.databind.JsonNode): String =
        draft
            .get("choices")
            .single { choice -> choice.get("isCorrect").booleanValue() }
            .get("text")
            .stringValue()

    private companion object {
        val NOW: Instant = Instant.parse("2026-07-25T06:00:00Z")
    }
}

@TestConfiguration(proxyBeanMethods = false)
class AdminQuizEndpointTestConfiguration {
    @Bean
    @Primary
    fun controllableQuizDraftProvider() = ControllableQuizDraftProvider()

    @Bean
    @Primary
    fun controllableQuizCommandStore(delegate: JpaQuizCommandStore) =
        ControllableQuizCommandStore(delegate)
}

class ControllableQuizCommandStore(
    private val delegate: QuizCommandStore,
) : QuizCommandStore {
    var failOnCreateAttempt: Int? = null
    private var createAttempt = 0

    override fun createDraft(
        content: QuizContent,
        now: Instant,
    ) = delegate.createDraft(content, now)

    override fun createDraftIfAbsent(
        content: QuizContent,
        now: Instant,
    ): QuizCommandResult.Success? {
        createAttempt += 1
        if (createAttempt == failOnCreateAttempt) {
            throw IllegalStateException("Injected nonduplicate batch failure.")
        }
        return delegate.createDraftIfAbsent(content, now)
    }

    override fun prepareDraftBatch(contents: List<QuizContent>) =
        delegate.prepareDraftBatch(contents)

    override fun findNovelDrafts(contents: List<QuizContent>): List<QuizContent> =
        delegate.findNovelDrafts(contents)

    override fun createRevision(
        approvedQuizId: Long,
        now: Instant,
    ) = delegate.createRevision(approvedQuizId, now)

    override fun updateDraft(
        quizId: Long,
        update: QuizDraftUpdate,
        now: Instant,
    ) = delegate.updateDraft(quizId, update, now)

    override fun approveDraft(
        quizId: Long,
        now: Instant,
    ) = delegate.approveDraft(quizId, now)

    override fun confirmDraft(quizId: Long) = delegate.confirmDraft(quizId)

    override fun rejectDraft(
        quizId: Long,
        reason: QuizRejectionReason?,
        now: Instant,
    ) = delegate.rejectDraft(quizId, reason, now)

    override fun fillClassification(
        quizId: Long,
        detailTag: DetailTag,
        errorPattern: ErrorPattern?,
    ) = delegate.fillClassification(quizId, detailTag, errorPattern)

    fun reset() {
        failOnCreateAttempt = null
        createAttempt = 0
    }
}

class ControllableQuizDraftProvider : QuizDraftProvider {
    var result: List<QuizContent> = emptyList()
    var resultFactory: ((QuizDraftProviderInput) -> List<QuizContent>)? = null
    var failure: RuntimeException? = null
    var callCount = 0
        private set
    var lastInput: QuizDraftProviderInput? = null
        private set

    override fun generate(input: QuizDraftProviderInput): List<QuizContent> {
        callCount += 1
        lastInput = input
        failure?.let { throw it }
        return resultFactory?.invoke(input) ?: result
    }

    fun reset() {
        val marker = UUID.randomUUID().toString()
        result =
            listOf(
                QuizContent(
                    tag = GrammarTag.PARTICLE_OBJECT,
                    difficulty = UserLevel.BEGINNER,
                    questionEn = "Choose the correct particle.",
                    sentenceKo = "저는 사과($marker) 먹어요.",
                    choices =
                        listOf(
                            QuizChoiceContent("은", false, 0),
                            QuizChoiceContent("를", true, 1),
                            QuizChoiceContent("에", false, 2),
                            QuizChoiceContent("이", false, 3),
                        ),
                    answerExplanationEn = "Admin endpoint test: $marker",
                ),
            )
        failure = null
        resultFactory = null
        callCount = 0
        lastInput = null
    }
}

private data class StoredQuiz(
    val status: String,
    val sentenceKo: String?,
)

private data class StoredRejection(
    val status: String,
    val reason: String?,
    val hasRejectedAt: Boolean,
)

private const val ADMIN_QUIZ_PATH = "/api/v1/admin/quizzes"
private const val GENERATE_PATH = "$ADMIN_QUIZ_PATH/generate-drafts"
private const val UNCLASSIFIED_PATH = "$ADMIN_QUIZ_PATH/unclassified"
private const val TAG_COUNTS_PATH = "$ADMIN_QUIZ_PATH/tag-counts"
