package io.github.dobbylee.cherryk.application.quiz

import io.github.dobbylee.cherryk.PostgreSqlIntegrationTest
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag
import io.github.dobbylee.cherryk.domain.grammar.LearningCategory
import io.github.dobbylee.cherryk.domain.quiz.QuizChoiceContent
import io.github.dobbylee.cherryk.domain.quiz.QuizContent
import io.github.dobbylee.cherryk.domain.quiz.QuizRejectionReason
import io.github.dobbylee.cherryk.domain.quiz.QuizStatus
import io.github.dobbylee.cherryk.domain.quiz.QuizType
import io.github.dobbylee.cherryk.domain.user.UserLevel
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

@SpringBootTest
class QuizCommandServiceIntegrationTest(
    @Autowired private val service: QuizCommandService,
    @Autowired private val jdbcClient: JdbcClient,
    @Autowired private val transactionManager: PlatformTransactionManager,
) : PostgreSqlIntegrationTest() {
    @Test
    fun `creates edits and approves a complete standalone draft`() {
        val ids = mutableListOf<Long>()
        try {
            val created = service.createDraft(content(), NOW)
            ids += created.quizId

            val updated =
                service.updateDraft(
                    quizId = created.quizId,
                    update = QuizDraftUpdate(questionEn = "Choose the best particle."),
                    now = NOW.plusSeconds(1),
                )
            val approved = service.approveDraft(created.quizId, NOW.plusSeconds(2))

            assertEquals(QuizStatus.DRAFT, assertIs<QuizCommandResult.Success>(updated).status)
            assertEquals(QuizStatus.APPROVED, assertIs<QuizCommandResult.Success>(approved).status)
            assertEquals(
                StoredQuiz(
                    status = "approved",
                    questionEn = "Choose the best particle.",
                    supersedesQuizId = null,
                ),
                findQuiz(created.quizId),
            )
            assertEquals(4, choiceCount(created.quizId))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `approved content cannot be edited or rejected`() {
        val ids = mutableListOf<Long>()
        try {
            val originalContent = content()
            val created = service.createDraft(originalContent, NOW)
            ids += created.quizId
            service.approveDraft(created.quizId, NOW.plusSeconds(1))

            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.NOT_EDITABLE),
                service.updateDraft(
                    quizId = created.quizId,
                    update = QuizDraftUpdate(sentenceKo = "바뀌면 안 되는 문장"),
                    now = NOW.plusSeconds(2),
                ),
            )
            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.NOT_EDITABLE),
                service.rejectDraft(created.quizId, QuizRejectionReason.OTHER, NOW.plusSeconds(2)),
            )
            assertEquals("approved", findQuiz(created.quizId).status)
            assertEquals(originalContent.sentenceKo, sentence(created.quizId))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `changing the correct choice clears the old answer before setting the new one`() {
        val ids = mutableListOf<Long>()
        try {
            val original =
                content().let { content ->
                    content.copy(
                        choices =
                            content.choices.map { choice ->
                                choice.copy(correct = choice.sortOrder == 3)
                            },
                    )
                }
            val created = service.createDraft(original, NOW)
            ids += created.quizId
            val replacement =
                original.choices.map { choice ->
                    choice.copy(correct = choice.sortOrder == 0)
                }

            val updated =
                service.updateDraft(
                    quizId = created.quizId,
                    update = QuizDraftUpdate(choices = replacement),
                    now = NOW.plusSeconds(1),
                )

            assertEquals(QuizStatus.DRAFT, assertIs<QuizCommandResult.Success>(updated).status)
            assertEquals(0, correctChoiceSortOrder(created.quizId))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `reverse-order concurrent draft batches do not deadlock`() {
        val first = content("concurrent-first-${UUID.randomUUID()}")
        val second = content("concurrent-second-${UUID.randomUUID()}")
        val executor = Executors.newFixedThreadPool(2)
        val barrier = CyclicBarrier(2)

        try {
            val forward =
                executor.submit<List<CreatedQuizDraft>> {
                    barrier.await()
                    service.createDrafts(listOf(first, second), NOW)
                }
            val reverse =
                executor.submit<List<CreatedQuizDraft>> {
                    barrier.await()
                    service.createDrafts(listOf(second, first), NOW)
                }

            val created = forward.get(10, TimeUnit.SECONDS) + reverse.get(10, TimeUnit.SECONDS)

            assertEquals(2, created.size)
            assertEquals(
                setOf(first.fingerprint(), second.fingerprint()),
                created.map { it.content.fingerprint() }.toSet(),
            )
        } finally {
            executor.shutdownNow()
            deleteQuizzes(findQuizIds(first, second))
        }
    }

    @Test
    fun `concurrent drafts with one learning target create only one quiz`() {
        val first = content("concurrent-learning-target-${UUID.randomUUID()}")
        val second =
            first.copy(
                choices =
                    first.choices.map { choice ->
                        if (choice.sortOrder == 0) choice.copy(text = "는-${UUID.randomUUID()}") else choice
                    },
            )
        val executor = Executors.newFixedThreadPool(2)
        val barrier = CyclicBarrier(2)

        try {
            val firstRequest =
                executor.submit<List<CreatedQuizDraft>> {
                    barrier.await()
                    service.createDrafts(listOf(first), NOW)
                }
            val secondRequest =
                executor.submit<List<CreatedQuizDraft>> {
                    barrier.await()
                    service.createDrafts(listOf(second), NOW)
                }

            val created = firstRequest.get(10, TimeUnit.SECONDS) + secondRequest.get(10, TimeUnit.SECONDS)

            assertEquals(1, created.size)
        } finally {
            executor.shutdownNow()
            deleteQuizzes(findQuizIds(first, second))
        }
    }

    @Test
    fun `approving a revision retires its prior approved quiz atomically`() {
        val ids = mutableListOf<Long>()
        try {
            val original = service.createDraft(content(), NOW)
            ids += original.quizId
            service.approveDraft(original.quizId, NOW.plusSeconds(1))
            val revision =
                assertIs<QuizCommandResult.Success>(
                    service.createRevision(original.quizId, NOW.plusSeconds(2)),
                )
            ids += revision.quizId
            service.updateDraft(
                quizId = revision.quizId,
                update = QuizDraftUpdate(questionEn = "Choose the revised answer."),
                now = NOW.plusSeconds(3),
            )

            val approved = service.approveDraft(revision.quizId, NOW.plusSeconds(4))

            assertEquals(QuizStatus.APPROVED, assertIs<QuizCommandResult.Success>(approved).status)
            assertEquals("retired", findQuiz(original.quizId).status)
            assertEquals(
                StoredQuiz(
                    status = "approved",
                    questionEn = "Choose the revised answer.",
                    supersedesQuizId = original.quizId,
                ),
                findQuiz(revision.quizId),
            )
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `revision edit rejects a learning target already used by another quiz`() {
        val ids = mutableListOf<Long>()
        try {
            val original = service.createDraft(content("original"), NOW)
            ids += original.quizId
            service.approveDraft(original.quizId, NOW.plusSeconds(1))

            val duplicate = service.createDraft(content("duplicate"), NOW.plusSeconds(2))
            ids += duplicate.quizId
            service.approveDraft(duplicate.quizId, NOW.plusSeconds(3))

            val revision =
                assertIs<QuizCommandResult.Success>(
                    service.createRevision(original.quizId, NOW.plusSeconds(4)),
                )
            ids += revision.quizId
            assertFailsWith<QuizDuplicateException> {
                service.updateDraft(
                    quizId = revision.quizId,
                    update =
                        QuizDraftUpdate(
                            tag = duplicateContent().tag,
                            difficulty = duplicateContent().difficulty,
                            sentenceKo = duplicateContent().sentenceKo,
                            choices = duplicateContent().choices,
                        ),
                    now = NOW.plusSeconds(5),
                )
            }

            assertEquals("approved", findQuiz(original.quizId).status)
            assertEquals("draft", findQuiz(revision.quizId).status)
            assertEquals("approved", findQuiz(duplicate.quizId).status)
            assertEquals("Choose the correct particle.", findQuiz(revision.quizId).questionEn)
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `revision target must still be approved`() {
        val ids = mutableListOf<Long>()
        try {
            val draft = service.createDraft(content(), NOW)
            ids += draft.quizId

            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.INVALID_REVISION_TARGET),
                service.createRevision(draft.quizId, NOW.plusSeconds(1)),
            )
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `revision can change away from and return to its superseded learning target`() {
        val ids = mutableListOf<Long>()
        val originalContent = content("revision-original-${UUID.randomUUID()}")
        val alternateContent = content("revision-alternate-${UUID.randomUUID()}")
        try {
            val original = service.createDraft(originalContent, NOW)
            ids += original.quizId
            service.approveDraft(original.quizId, NOW.plusSeconds(1))
            val revision =
                assertIs<QuizCommandResult.Success>(
                    service.createRevision(original.quizId, NOW.plusSeconds(2)),
                )
            ids += revision.quizId

            assertIs<QuizCommandResult.Success>(
                service.updateDraft(
                    quizId = revision.quizId,
                    update = alternateContent.asUpdate(),
                    now = NOW.plusSeconds(3),
                ),
            )
            assertIs<QuizCommandResult.Success>(
                service.updateDraft(
                    quizId = revision.quizId,
                    update = originalContent.asUpdate(),
                    now = NOW.plusSeconds(4),
                ),
            )

            assertEquals(originalContent.sentenceKo, sentence(revision.quizId))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `a migrated missing_word revision keeps its classification and identity`() {
        val ids = mutableListOf<Long>()
        val migrated = StoredClassification("missing_word", "particles", "particle_object", "omission")
        try {
            val original =
                service.createDraft(content().copy(tag = GrammarTag.MISSING_WORD), NOW)
            ids += original.quizId
            service.approveDraft(original.quizId, NOW.plusSeconds(1))
            jdbcClient
                .sql(
                    """
                    UPDATE quiz_questions
                    SET category_code = 'particles', detail_tag = 'particle_object', error_pattern = 'omission'
                    WHERE id = :id
                    """.trimIndent(),
                ).param("id", original.quizId)
                .update()

            val revision =
                assertIs<QuizCommandResult.Success>(
                    service.createRevision(original.quizId, NOW.plusSeconds(2)),
                )
            ids += revision.quizId
            assertEquals(migrated, classification(revision.quizId))

            // A tab opened before the detail tag existed always sends the unchanged tag.
            listOf(
                QuizDraftUpdate(answerExplanationEn = "Clearer."),
                QuizDraftUpdate(tag = GrammarTag.MISSING_WORD, questionEn = "Choose the missing part."),
                QuizDraftUpdate(detailTag = DetailTag.PARTICLE_OBJECT, errorPattern = ErrorPattern.OMISSION),
            ).forEachIndexed { index, update ->
                assertIs<QuizCommandResult.Success>(
                    service.updateDraft(revision.quizId, update, NOW.plusSeconds(3L + index)),
                )
                assertEquals(migrated, classification(revision.quizId))
                assertEquals(fingerprint(original.quizId), fingerprint(revision.quizId))
            }
            assertEquals(1, learningTargetCount(original.quizId))
            assertEquals(0, learningTargetCount(revision.quizId))
            service.reviewDraft(
                revision.quizId,
                QuizDraftUpdate(tag = GrammarTag.MISSING_WORD),
                QuizStatus.APPROVED,
                NOW.plusSeconds(9),
            )
            assertEquals("approved", findQuiz(revision.quizId).status)
            assertEquals(migrated, classification(revision.quizId))
            assertEquals(migrated, classification(original.quizId))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `changing only the answer of a migrated draft keeps the detail tag until an admin corrects it`() {
        val ids = mutableListOf<Long>()
        try {
            val draft = service.createDraft(content().copy(tag = GrammarTag.MISSING_WORD), NOW)
            ids += draft.quizId
            storeClassification(draft.quizId, "'particles'", "'particle_object'", "'omission'")
            val replacement =
                content().choices.map { choice -> choice.copy(correct = choice.sortOrder == 0) }

            assertIs<QuizCommandResult.Success>(
                service.updateDraft(
                    draft.quizId,
                    QuizDraftUpdate(tag = GrammarTag.MISSING_WORD, choices = replacement),
                    NOW.plusSeconds(1),
                ),
            )
            assertEquals(
                StoredClassification("missing_word", "particles", "particle_object", "omission"),
                classification(draft.quizId),
            )

            assertIs<QuizCommandResult.Success>(
                service.updateDraft(
                    draft.quizId,
                    QuizDraftUpdate(detailTag = DetailTag.PARTICLE_TOPIC),
                    NOW.plusSeconds(2),
                ),
            )
            assertEquals(
                StoredClassification("particle_topic", "particles", "particle_topic", "omission"),
                classification(draft.quizId),
            )
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `changing a draft tag classifies it again by that tag`() {
        val ids = mutableListOf<Long>()
        try {
            val created = service.createDraft(content(), NOW)
            ids += created.quizId
            listOf(
                GrammarTag.HONORIFIC to StoredClassification("honorific", "politeness_style", null, null),
                GrammarTag.SPACING to StoredClassification("spacing", "spelling_spacing", "spacing", null),
                GrammarTag.MISSING_WORD to StoredClassification("missing_word", "word_choice", null, "omission"),
            ).forEach { (tag, expected) ->
                storeClassification(created.quizId, "'particles'", "'particle_object'", "'addition'")

                assertIs<QuizCommandResult.Success>(
                    service.updateDraft(created.quizId, QuizDraftUpdate(tag = tag), NOW.plusSeconds(1)),
                )

                assertEquals(expected, classification(created.quizId))
            }
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `an unmapped row keeps the reconcile mark until its classification changes`() {
        val ids = mutableListOf<Long>()
        try {
            val original = service.createDraft(content().copy(tag = GrammarTag.VERB_CONJUGATION), NOW)
            ids += original.quizId
            storeClassification(original.quizId, "NULL", "NULL", "NULL")
            service.approveDraft(original.quizId, NOW.plusSeconds(1))
            val revision =
                assertIs<QuizCommandResult.Success>(
                    service.createRevision(original.quizId, NOW.plusSeconds(2)),
                )
            ids += revision.quizId

            service.updateDraft(
                revision.quizId,
                QuizDraftUpdate(tag = GrammarTag.VERB_CONJUGATION, answerExplanationEn = "Clearer."),
                NOW.plusSeconds(3),
            )
            assertEquals(
                StoredClassification("verb_conjugation", null, null, null),
                classification(revision.quizId),
            )

            service.updateDraft(
                revision.quizId,
                QuizDraftUpdate(detailTag = DetailTag.ENDING_FINAL),
                NOW.plusSeconds(4),
            )
            assertEquals(
                StoredClassification("verb_conjugation", "verb_endings", "ending_final", null),
                classification(revision.quizId),
            )
            assertEquals(fingerprint(original.quizId), fingerprint(revision.quizId))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `a detail tag that changes the tag passes the duplicate checks`() {
        val ids = mutableListOf<Long>()
        val marker = UUID.randomUUID().toString()
        try {
            val existing =
                service.createDraft(content(marker).copy(tag = GrammarTag.PARTICLE_TOPIC), NOW)
            ids += existing.quizId
            val draft = service.createDraft(content(marker), NOW)
            ids += draft.quizId
            val before = classification(draft.quizId)
            val beforeFingerprint = fingerprint(draft.quizId)

            // particle_other shares the v1 tag, so it is checked against the same quizzes.
            listOf(DetailTag.PARTICLE_TOPIC, DetailTag.PARTICLE_OTHER).forEach { detailTag ->
                assertFailsWith<QuizDuplicateException> {
                    service.updateDraft(draft.quizId, QuizDraftUpdate(detailTag = detailTag), NOW.plusSeconds(1))
                }
            }
            assertEquals(before, classification(draft.quizId))
            assertEquals(beforeFingerprint, fingerprint(draft.quizId))

            assertIs<QuizCommandResult.Success>(
                service.updateDraft(
                    draft.quizId,
                    QuizDraftUpdate(detailTag = DetailTag.PARTICLE_LOCATION),
                    NOW.plusSeconds(2),
                ),
            )
            assertEquals(2, learningTargetCount(draft.quizId))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `an invalid classification changes nothing and approved quizzes refuse edits`() {
        val ids = mutableListOf<Long>()
        try {
            val draft = service.createDraft(content(), NOW)
            ids += draft.quizId
            val before = classification(draft.quizId)
            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.INVALID_CLASSIFICATION),
                service.reviewDraft(
                    draft.quizId,
                    QuizDraftUpdate(
                        questionEn = "Changed.",
                        tag = GrammarTag.HONORIFIC,
                        detailTag = DetailTag.SPACING,
                    ),
                    QuizStatus.APPROVED,
                    NOW.plusSeconds(1),
                ),
            )
            assertEquals(before, classification(draft.quizId))
            assertEquals(
                StoredQuiz("draft", "Choose the correct particle.", null),
                findQuiz(draft.quizId),
            )

            service.approveDraft(draft.quizId, NOW.plusSeconds(2))
            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.NOT_EDITABLE),
                service.updateDraft(
                    draft.quizId,
                    QuizDraftUpdate(detailTag = DetailTag.PARTICLE_TOPIC),
                    NOW.plusSeconds(3),
                ),
            )
            assertEquals(before, classification(draft.quizId))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `filling an approved quiz changes only its classification and only once`() {
        val ids = mutableListOf<Long>()
        try {
            val quiz = service.createDraft(content().copy(tag = GrammarTag.HONORIFIC), NOW)
            ids += quiz.quizId
            assertEquals(
                QuizClassificationResult.Failure(QuizCommandFailure.NOT_APPROVED),
                service.fillClassification(quiz.quizId, DetailTag.SPEECH_LEVEL, null),
            )
            service.approveDraft(quiz.quizId, NOW.plusSeconds(1))
            storeClassification(quiz.quizId, "NULL", "NULL", "NULL")
            val before = contentSnapshot(quiz.quizId)

            assertEquals(
                QuizClassificationResult.Failure(QuizCommandFailure.INVALID_CLASSIFICATION),
                service.fillClassification(quiz.quizId, DetailTag.NATURALNESS, null),
            )
            assertEquals(
                StoredClassification("honorific", null, null, null),
                classification(quiz.quizId),
            )

            assertEquals(
                QuizClassificationResult.Success(
                    quizId = quiz.quizId,
                    category = LearningCategory.POLITENESS_STYLE,
                    detailTag = DetailTag.SPEECH_LEVEL,
                    errorPattern = ErrorPattern.SUBSTITUTION,
                ),
                service.fillClassification(quiz.quizId, DetailTag.SPEECH_LEVEL, ErrorPattern.SUBSTITUTION),
            )
            val filled =
                StoredClassification("honorific", "politeness_style", "speech_level", "substitution")
            assertEquals(filled, classification(quiz.quizId))
            assertEquals(before, contentSnapshot(quiz.quizId))

            listOf(DetailTag.HONORIFIC_SUBJECT, DetailTag.SPEECH_LEVEL).forEach { detailTag ->
                assertEquals(
                    QuizClassificationResult.Failure(QuizCommandFailure.CLASSIFICATION_ALREADY_SET),
                    service.fillClassification(quiz.quizId, detailTag, null),
                )
            }
            assertEquals(filled, classification(quiz.quizId))
            assertEquals(
                QuizClassificationResult.Failure(QuizCommandFailure.NOT_FOUND),
                service.fillClassification(Long.MAX_VALUE, DetailTag.SPEECH_LEVEL, null),
            )
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `concurrent fills of one approved quiz store only the first detail tag`() {
        val ids = mutableListOf<Long>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val quiz = service.createDraft(content().copy(tag = GrammarTag.HONORIFIC), NOW)
            ids += quiz.quizId
            service.approveDraft(quiz.quizId, NOW.plusSeconds(1))

            val second =
                requireNotNull(
                    TransactionTemplate(transactionManager).execute {
                        assertIs<QuizClassificationResult.Success>(
                            service.fillClassification(quiz.quizId, DetailTag.SPEECH_LEVEL, null),
                        )
                        val waiting =
                            executor.submit<QuizClassificationResult> {
                                service.fillClassification(quiz.quizId, DetailTag.HONORIFIC_SUBJECT, null)
                            }
                        // The first fill commits only after PostgreSQL reports the second one waiting for it.
                        awaitBlockedByThisTransaction(waiting::isDone)
                        waiting
                    },
                ).get(10, TimeUnit.SECONDS)

            assertEquals(
                QuizClassificationResult.Failure(QuizCommandFailure.CLASSIFICATION_ALREADY_SET),
                second,
            )
            assertEquals(
                StoredClassification("honorific", "politeness_style", "speech_level", null),
                classification(quiz.quizId),
            )
        } finally {
            executor.shutdownNow()
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `long grammar learning targets use a fixed width history identity`() {
        val longContent =
            content("long-${UUID.randomUUID()}").copy(
                sentenceKo = "가".repeat(10_000),
            )
        val ids = mutableListOf<Long>()
        try {
            val created = service.createDraft(longContent, NOW)
            ids += created.quizId

            assertEquals(
                64,
                jdbcClient
                    .sql(
                        """
                        SELECT char_length(target_digest)
                        FROM quiz_learning_targets
                        WHERE quiz_question_id = :quizId
                        """.trimIndent(),
                    ).param("quizId", created.quizId)
                    .query(Int::class.java)
                    .single(),
            )
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `vocabulary target history blocks reworded and rejected duplicates`() {
        val first = vocabularyContent("A place where people can borrow books.")
        val reworded = vocabularyContent("A public building that lends books.")
        val ids = mutableListOf<Long>()
        try {
            val created = service.createDrafts(listOf(first), NOW).single()
            ids += created.result.quizId

            assertEquals(emptyList(), service.createDrafts(listOf(reworded), NOW.plusSeconds(1)))
            assertEquals(
                QuizStatus.REJECTED,
                assertIs<QuizCommandResult.Success>(
                    service.rejectDraft(created.result.quizId, null, NOW.plusSeconds(1)),
                ).status,
            )
            assertEquals(emptyList(), service.createDrafts(listOf(reworded), NOW.plusSeconds(2)))
            assertEquals(
                1,
                jdbcClient
                    .sql(
                        """
                        SELECT count(*)
                        FROM quiz_learning_targets
                        WHERE quiz_type = 'vocabulary'
                          AND tag = 'word_choice'
                          AND target_key = '도서관'
                          AND quiz_question_id = :quizId
                        """.trimIndent(),
                    ).param("quizId", created.result.quizId)
                    .query(Int::class.java)
                    .single(),
            )
        } finally {
            deleteQuizzes(ids)
            jdbcClient
                .sql(
                    """
                    DELETE FROM quiz_learning_targets
                    WHERE quiz_type = 'vocabulary'
                      AND tag = 'word_choice'
                      AND target_key = '도서관'
                    """.trimIndent(),
                ).update()
        }
    }

    @Test
    fun `grammar target history ignores reworded instructions and distractors`() {
        val first = content("same-learning-target")
        val reworded =
            first.copy(
                questionEn = "Pick the right answer.",
                choices =
                    first.choices.map { choice ->
                        if (choice.sortOrder == 0) choice.copy(text = "는-same-learning-target") else choice
                    },
            )
        val ids = mutableListOf<Long>()
        try {
            val created = service.createDrafts(listOf(first), NOW).single()
            ids += created.result.quizId

            assertEquals(emptyList(), service.createDrafts(listOf(reworded), NOW.plusSeconds(1)))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `rejected draft is retained with its reason and cannot be reviewed again`() {
        val ids = mutableListOf<Long>()
        try {
            val originalContent = content()
            val created = service.createDraft(originalContent, NOW)
            ids += created.quizId

            val rejected =
                service.rejectDraft(created.quizId, QuizRejectionReason.MULTIPLE_CORRECT, NOW.plusSeconds(1))

            assertEquals(
                QuizCommandResult.Success(quizId = created.quizId, status = QuizStatus.REJECTED),
                rejected,
            )
            assertEquals(
                StoredRejection(
                    status = "rejected",
                    reason = "multiple_correct",
                    rejectedAt = NOW.plusSeconds(1),
                    updatedAt = NOW.plusSeconds(1),
                ),
                findRejection(created.quizId),
            )
            assertEquals(4, choiceCount(created.quizId))
            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.NOT_EDITABLE),
                service.updateDraft(
                    quizId = created.quizId,
                    update = QuizDraftUpdate(sentenceKo = "바뀌면 안 되는 문장"),
                    now = NOW.plusSeconds(2),
                ),
            )
            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.NOT_EDITABLE),
                service.approveDraft(created.quizId, NOW.plusSeconds(2)),
            )
            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.NOT_EDITABLE),
                service.rejectDraft(created.quizId, null, NOW.plusSeconds(2)),
            )
            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.INVALID_REVISION_TARGET),
                service.createRevision(created.quizId, NOW.plusSeconds(2)),
            )
            assertEquals(originalContent.sentenceKo, sentence(created.quizId))
            assertEquals(
                StoredRejection(
                    status = "rejected",
                    reason = "multiple_correct",
                    rejectedAt = NOW.plusSeconds(1),
                    updatedAt = NOW.plusSeconds(1),
                ),
                findRejection(created.quizId),
            )
            assertEquals(
                QuizCommandResult.Failure(QuizCommandFailure.NOT_FOUND),
                service.rejectDraft(Long.MAX_VALUE, null, NOW),
            )
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `rejected standalone draft keeps its fingerprint and target reserved`() {
        val ids = mutableListOf<Long>()
        try {
            val rejectedContent = content()
            val created = service.createDraft(rejectedContent, NOW)
            ids += created.quizId
            service.rejectDraft(created.quizId, QuizRejectionReason.DUPLICATE, NOW.plusSeconds(1))

            assertFailsWith<QuizDuplicateException> {
                service.createDraft(rejectedContent, NOW.plusSeconds(2))
            }
            assertEquals(emptyList(), service.createDrafts(listOf(rejectedContent), NOW.plusSeconds(2)))
            assertEquals(emptyList(), service.findNovelDrafts(listOf(rejectedContent)))
            assertEquals(1, quizCountByFingerprint(rejectedContent))
        } finally {
            deleteQuizzes(ids)
        }
    }

    @Test
    fun `rejected revision allows a fresh revision while its changed target stays reserved`() {
        val ids = mutableListOf<Long>()
        val originalContent = content("rejected-revision-original-${UUID.randomUUID()}")
        val alternateContent = content("rejected-revision-alternate-${UUID.randomUUID()}")
        try {
            val original = service.createDraft(originalContent, NOW)
            ids += original.quizId
            service.approveDraft(original.quizId, NOW.plusSeconds(1))
            val firstRevision =
                assertIs<QuizCommandResult.Success>(
                    service.createRevision(original.quizId, NOW.plusSeconds(2)),
                )
            ids += firstRevision.quizId
            assertIs<QuizCommandResult.Success>(
                service.updateDraft(
                    quizId = firstRevision.quizId,
                    update = alternateContent.asUpdate(),
                    now = NOW.plusSeconds(3),
                ),
            )
            assertEquals(
                QuizStatus.REJECTED,
                assertIs<QuizCommandResult.Success>(
                    service.rejectDraft(firstRevision.quizId, QuizRejectionReason.OFF_TARGET, NOW.plusSeconds(4)),
                ).status,
            )

            val secondRevision =
                assertIs<QuizCommandResult.Success>(
                    service.createRevision(original.quizId, NOW.plusSeconds(5)),
                )
            ids += secondRevision.quizId
            assertFailsWith<QuizDuplicateException> {
                service.updateDraft(
                    quizId = secondRevision.quizId,
                    update = alternateContent.asUpdate(),
                    now = NOW.plusSeconds(6),
                )
            }
            assertFailsWith<QuizDuplicateException> {
                service.createDraft(alternateContent, NOW.plusSeconds(6))
            }
            assertEquals(
                QuizStatus.APPROVED,
                assertIs<QuizCommandResult.Success>(
                    service.approveDraft(secondRevision.quizId, NOW.plusSeconds(7)),
                ).status,
            )

            assertEquals("retired", findQuiz(original.quizId).status)
            assertEquals("rejected", findQuiz(firstRevision.quizId).status)
            assertEquals(
                StoredQuiz(
                    status = "approved",
                    questionEn = originalContent.questionEn,
                    supersedesQuizId = original.quizId,
                ),
                findQuiz(secondRevision.quizId),
            )
        } finally {
            deleteQuizzes(ids)
        }
    }

    private fun content(marker: String = UUID.randomUUID().toString()) =
        QuizContent(
            tag = GrammarTag.PARTICLE_OBJECT,
            difficulty = UserLevel.BEGINNER,
            questionEn = "Choose the correct particle.",
            sentenceKo = "저는 물($marker) 마셔요.",
            choices =
                listOf(
                    QuizChoiceContent("은-$marker", false, 0),
                    QuizChoiceContent("을-$marker", true, 1),
                    QuizChoiceContent("에-$marker", false, 2),
                    QuizChoiceContent("이-$marker", false, 3),
                ),
            answerExplanationEn = "Use 을.",
        )

    private fun duplicateContent() = content("duplicate")

    private fun QuizContent.asUpdate() =
        QuizDraftUpdate(
            tag = tag,
            difficulty = difficulty,
            questionEn = questionEn,
            sentenceKo = sentenceKo,
            choices = choices,
            answerExplanationEn = answerExplanationEn,
        )

    private fun vocabularyContent(questionEn: String) =
        QuizContent(
            tag = GrammarTag.WORD_CHOICE,
            difficulty = UserLevel.BEGINNER,
            questionEn = questionEn,
            sentenceKo = null,
            choices =
                listOf(
                    QuizChoiceContent("도서관", true, 0),
                    QuizChoiceContent("병원", false, 1),
                    QuizChoiceContent("학교", false, 2),
                    QuizChoiceContent("시장", false, 3),
                ),
            answerExplanationEn = "Library.",
            quizType = QuizType.VOCABULARY,
        )

    private fun findQuiz(id: Long): StoredQuiz =
        jdbcClient
            .sql(
                """
                SELECT status, question_en, supersedes_quiz_id
                FROM quiz_questions
                WHERE id = :id
                """.trimIndent(),
            ).param("id", id)
            .query { resultSet, _ ->
                StoredQuiz(
                    status = resultSet.getString("status"),
                    questionEn = resultSet.getString("question_en"),
                    supersedesQuizId =
                        resultSet.getLong("supersedes_quiz_id").let { value ->
                            if (resultSet.wasNull()) null else value
                        },
                )
            }.single()

    private fun storeClassification(
        id: Long,
        category: String,
        detailTag: String,
        errorPattern: String,
    ) {
        jdbcClient
            .sql(
                """
                UPDATE quiz_questions
                SET category_code = $category, detail_tag = $detailTag, error_pattern = $errorPattern
                WHERE id = :id
                """.trimIndent(),
            ).param("id", id)
            .update()
    }

    private fun awaitBlockedByThisTransaction(finishedEarly: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (System.nanoTime() < deadline) {
            val blocked =
                jdbcClient
                    .sql(
                        """
                        SELECT EXISTS (
                            SELECT 1 FROM pg_locks
                            WHERE NOT granted
                              AND pg_backend_pid() = ANY (pg_blocking_pids(pid))
                        )
                        """.trimIndent(),
                    ).query(Boolean::class.java)
                    .single()
            if (blocked) {
                return
            }
            check(!finishedEarly()) { "The second fill did not wait for the first." }
            Thread.onSpinWait()
        }
        throw TimeoutException("The second fill never waited for the first.")
    }

    /** Everything about the quiz except its classification. */
    private fun contentSnapshot(id: Long): String =
        jdbcClient
            .sql(
                """
                SELECT concat(
                    to_jsonb(quiz) - 'category_code' - 'detail_tag' - 'error_pattern',
                    (SELECT jsonb_agg(to_jsonb(choice) ORDER BY choice.id)
                     FROM quiz_choices choice WHERE choice.quiz_question_id = quiz.id),
                    (SELECT jsonb_agg(to_jsonb(target) ORDER BY target.id)
                     FROM quiz_learning_targets target WHERE target.quiz_question_id = quiz.id)
                )
                FROM quiz_questions quiz
                WHERE quiz.id = :id
                """.trimIndent(),
            ).param("id", id)
            .query(String::class.java)
            .single()

    private fun learningTargetCount(id: Long): Int =
        jdbcClient
            .sql("SELECT count(*) FROM quiz_learning_targets WHERE quiz_question_id = :id")
            .param("id", id)
            .query(Int::class.java)
            .single()

    private fun classification(id: Long): StoredClassification =
        jdbcClient
            .sql("SELECT tag, category_code, detail_tag, error_pattern FROM quiz_questions WHERE id = :id")
            .param("id", id)
            .query { resultSet, _ ->
                StoredClassification(
                    tag = resultSet.getString("tag"),
                    category = resultSet.getString("category_code"),
                    detailTag = resultSet.getString("detail_tag"),
                    errorPattern = resultSet.getString("error_pattern"),
                )
            }.single()

    private fun fingerprint(id: Long): String =
        jdbcClient
            .sql("SELECT content_fingerprint FROM quiz_questions WHERE id = :id")
            .param("id", id)
            .query(String::class.java)
            .single()

    private fun findRejection(id: Long): StoredRejection =
        jdbcClient
            .sql(
                """
                SELECT status, rejection_reason, rejected_at, updated_at
                FROM quiz_questions
                WHERE id = :id
                """.trimIndent(),
            ).param("id", id)
            .query { resultSet, _ ->
                StoredRejection(
                    status = resultSet.getString("status"),
                    reason = resultSet.getString("rejection_reason"),
                    rejectedAt =
                        resultSet.getObject("rejected_at", OffsetDateTime::class.java)?.toInstant(),
                    updatedAt = resultSet.getObject("updated_at", OffsetDateTime::class.java).toInstant(),
                )
            }.single()

    private fun quizCountByFingerprint(content: QuizContent): Int =
        jdbcClient
            .sql("SELECT count(*) FROM quiz_questions WHERE content_fingerprint = :fingerprint")
            .param("fingerprint", content.fingerprint())
            .query(Int::class.java)
            .single()

    private fun choiceCount(id: Long): Int =
        jdbcClient
            .sql("SELECT count(*) FROM quiz_choices WHERE quiz_question_id = :id")
            .param("id", id)
            .query(Int::class.java)
            .single()

    private fun correctChoiceSortOrder(id: Long): Int =
        jdbcClient
            .sql(
                """
                SELECT sort_order
                FROM quiz_choices
                WHERE quiz_question_id = :id
                  AND is_correct
                """.trimIndent(),
            ).param("id", id)
            .query(Int::class.java)
            .single()

    private fun sentence(id: Long): String =
        jdbcClient
            .sql("SELECT sentence_ko FROM quiz_questions WHERE id = :id")
            .param("id", id)
            .query(String::class.java)
            .single()

    private fun findQuizIds(
        first: QuizContent,
        second: QuizContent,
    ): List<Long> =
        jdbcClient
            .sql(
                """
                SELECT id
                FROM quiz_questions
                WHERE content_fingerprint IN (:first, :second)
                ORDER BY id DESC
                """.trimIndent(),
            ).param("first", first.fingerprint())
            .param("second", second.fingerprint())
            .query(Long::class.java)
            .list()
            .filterNotNull()

    private fun deleteQuizzes(ids: List<Long>) {
        ids.asReversed().forEach { id ->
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

    private companion object {
        val NOW: Instant = Instant.parse("2026-07-25T05:00:00Z")
    }
}

private data class StoredQuiz(
    val status: String,
    val questionEn: String,
    val supersedesQuizId: Long?,
)

private data class StoredClassification(
    val tag: String,
    val category: String?,
    val detailTag: String?,
    val errorPattern: String?,
)

private data class StoredRejection(
    val status: String,
    val reason: String?,
    val rejectedAt: Instant?,
    val updatedAt: Instant,
)
