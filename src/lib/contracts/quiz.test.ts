import { describe, expect, it } from "vitest";
import fixtures from "./fixtures/api-v1.json";
import { GrammarTags } from "./grammar-tags";
import {
  AdminQuizDeleteResponseSchema,
  AdminQuizDraftGenerationResponseSchema,
  AdminQuizTagCountsResponseSchema,
  QuizDraftInputSchema,
  AdminQuizUpdateRequestSchema,
  AdminQuizUpdateResponseSchema,
  QuizAttemptRequestSchema,
  QuizAttemptResponseSchema,
  QuizRecommendationQuerySchema,
  QuizRejectionReasonSchema,
  QuizRecommendationResponseSchema,
} from "./quiz";

const completeTagCounts = GrammarTags.map((tag) => ({
  tag,
  totalCount: 3,
  approvedCount: 2,
  draftCount: 1,
}));

describe("QuizDraftInputSchema", () => {
  it("rejects unbounded draft generation counts", () => {
    expect(
      QuizDraftInputSchema.safeParse({
        quizType: "grammar",
        tag: "particle_object",
        difficulty: "beginner",
        count: 100,
      }).success,
    ).toBe(false);
  });

  it("requires vocabulary drafts to use the word choice tag", () => {
    expect(
      QuizDraftInputSchema.safeParse({
        quizType: "vocabulary",
        tag: "particle_object",
        difficulty: "beginner",
        count: 1,
      }).success,
    ).toBe(false);
  });

  it.each([
    [{ detailTag: "speech_level" }, true],
    [{ detailTag: "word_meaning", errorPattern: "omission" }, true],
    [{ quizType: "vocabulary", detailTag: "word_meaning" }, true],
    [{}, false],
    [{ errorPattern: "omission" }, false],
    [{ tag: "particle_object", errorPattern: "omission" }, false],
    [{ quizType: "vocabulary", detailTag: "spelling" }, false],
  ])("checks the classification of %j", (classification, valid) => {
    expect(
      QuizDraftInputSchema.safeParse({
        quizType: "grammar",
        difficulty: "beginner",
        count: 1,
        ...classification,
      }).success,
    ).toBe(valid);
  });

  it("accepts drafts from a server that does not send a detail tag", () => {
    const [draft] = fixtures.adminQuizDraftResponse.drafts;
    const legacyDraft = {
      ...draft,
      detailTag: undefined,
      errorPattern: undefined,
    };
    expect(
      AdminQuizDraftGenerationResponseSchema.safeParse({
        drafts: [legacyDraft],
      }).success,
    ).toBe(true);
  });
});

describe("QuizRecommendationQuerySchema", () => {
  it("accepts the full v1 grammar tag set", () => {
    expect(
      QuizRecommendationQuerySchema.safeParse({
        tags: GrammarTags,
      }).success,
    ).toBe(true);
  });
});

describe("QuizRecommendationResponseSchema", () => {
  it("requires valid approved and active tag lists", () => {
    expect(
      QuizRecommendationResponseSchema.safeParse({
        quizzes: [],
        availableTags: ["not_allowed"],
        activeTags: [],
        progress: {
          solvedCount: 0,
          totalCount: 0,
          attemptCount: 0,
          correctCount: 0,
        },
      }).success,
    ).toBe(false);
  });

  it("accepts vocabulary definitions only when the Korean sentence is absent", () => {
    const vocabularyQuiz = {
      id: "42",
      quizType: "vocabulary",
      tag: "word_choice",
      difficulty: "beginner",
      questionEn: "A place where people can borrow books.",
      sentenceKo: null,
      choices: [
        { id: "101", text: "도서관" },
        { id: "102", text: "병원" },
        { id: "103", text: "학교" },
        { id: "104", text: "시장" },
      ],
      attemptCount: 0,
    };
    const response = {
      quizzes: [vocabularyQuiz],
      availableTags: ["word_choice"],
      activeTags: [],
      progress: {
        solvedCount: 0,
        totalCount: 1,
        attemptCount: 0,
        correctCount: 0,
      },
    };

    expect(QuizRecommendationResponseSchema.safeParse(response).success).toBe(
      true,
    );
    expect(
      QuizRecommendationResponseSchema.safeParse({
        ...response,
        quizzes: [
          {
            ...vocabularyQuiz,
            sentenceKo: "설명에 맞는 단어를 고르세요.",
          },
        ],
      }).success,
    ).toBe(false);
  });

  it("accepts quizzes with a category and from a backend without one", () => {
    const response = fixtures.quizRecommendationResponse;
    const { category, ...olderQuiz } = response.quizzes[0];
    const older = { ...response, quizzes: [olderQuiz] };

    expect(category).toBe("particles");
    expect(QuizRecommendationResponseSchema.parse(older)).toEqual(older);
    expect(
      QuizRecommendationResponseSchema.safeParse({
        ...response,
        quizzes: [{ ...olderQuiz, category: null }],
      }).success,
    ).toBe(false);
  });

  it("rejects impossible progress counts", () => {
    expect(
      QuizRecommendationResponseSchema.safeParse({
        quizzes: [],
        availableTags: [],
        activeTags: [],
        progress: {
          solvedCount: 2,
          totalCount: 1,
          attemptCount: 1,
          correctCount: 2,
        },
      }).success,
    ).toBe(false);
  });
});

describe("QuizAttemptRequestSchema", () => {
  it("requires positive decimal quiz and selected choice ids", () => {
    expect(
      QuizAttemptRequestSchema.safeParse({
        quizId: "not-an-id",
        selectedChoiceId: "33",
      }).success,
    ).toBe(false);
    expect(
      QuizAttemptRequestSchema.safeParse({
        quizId: "32",
        selectedChoiceId: "33333333-3333-4333-8333-333333333333",
      }).success,
    ).toBe(false);
  });
});

describe("QuizRejectionReasonSchema", () => {
  it("accepts only the rejection reason codes shared with the backend", () => {
    expect(QuizRejectionReasonSchema.options).toEqual(
      fixtures.adminQuizRejectionReasons,
    );
    expect(QuizRejectionReasonSchema.safeParse("free text").success).toBe(
      false,
    );
    expect(QuizRejectionReasonSchema.safeParse("").success).toBe(false);
  });
});

describe("AdminQuizUpdateRequestSchema", () => {
  it("rejects empty updates", () => {
    expect(AdminQuizUpdateRequestSchema.safeParse({}).success).toBe(false);
  });

  it("does not retain rejected quiz status", () => {
    expect(
      AdminQuizUpdateRequestSchema.safeParse({ status: "rejected" }).success,
    ).toBe(false);
  });

  it("requires exactly one correct choice when choices are updated", () => {
    expect(
      AdminQuizUpdateRequestSchema.safeParse({
        choices: [
          { text: "은", isCorrect: false, sortOrder: 0 },
          { text: "를", isCorrect: true, sortOrder: 1 },
          { text: "에", isCorrect: true, sortOrder: 2 },
          { text: "이", isCorrect: false, sortOrder: 3 },
        ],
      }).success,
    ).toBe(false);
  });

  it("requires unique choice sort orders", () => {
    expect(
      AdminQuizUpdateRequestSchema.safeParse({
        choices: [
          { text: "은", isCorrect: false, sortOrder: 0 },
          { text: "를", isCorrect: true, sortOrder: 0 },
          { text: "에", isCorrect: false, sortOrder: 2 },
          { text: "이", isCorrect: false, sortOrder: 3 },
        ],
      }).success,
    ).toBe(false);
  });

  it("rejects choice sort orders outside zero through three", () => {
    expect(
      AdminQuizUpdateRequestSchema.safeParse({
        choices: [
          { text: "은", isCorrect: false, sortOrder: 0 },
          { text: "를", isCorrect: true, sortOrder: 1 },
          { text: "에", isCorrect: false, sortOrder: 2 },
          { text: "이", isCorrect: false, sortOrder: 4 },
        ],
      }).success,
    ).toBe(false);
  });

  it("rejects unknown choice fields", () => {
    ["id", "legacyId"].forEach((unknownField) => {
      expect(
        AdminQuizUpdateRequestSchema.safeParse({
          choices: [
            {
              [unknownField]: "101",
              text: "은",
              isCorrect: false,
              sortOrder: 0,
            },
            {
              text: "를",
              isCorrect: true,
              sortOrder: 1,
            },
            { text: "에", isCorrect: false, sortOrder: 2 },
            { text: "이", isCorrect: false, sortOrder: 3 },
          ],
        }).success,
      ).toBe(false);
    });
  });
});

describe("AdminQuizTagCountsResponseSchema", () => {
  it("accepts one internally consistent count for every quiz tag", () => {
    expect(
      AdminQuizTagCountsResponseSchema.safeParse({
        tagCounts: completeTagCounts,
      }).success,
    ).toBe(true);
  });

  it("rejects missing, duplicate, and inconsistent tag counts", () => {
    expect(
      AdminQuizTagCountsResponseSchema.safeParse({
        tagCounts: completeTagCounts.slice(1),
      }).success,
    ).toBe(false);
    expect(
      AdminQuizTagCountsResponseSchema.safeParse({
        tagCounts: [completeTagCounts[0], ...completeTagCounts.slice(0, -1)],
      }).success,
    ).toBe(false);
    expect(
      AdminQuizTagCountsResponseSchema.safeParse({
        tagCounts: [
          { ...completeTagCounts[0], totalCount: 4 },
          ...completeTagCounts.slice(1),
        ],
      }).success,
    ).toBe(false);
  });
});

describe("Spring admin quiz entity ids", () => {
  it("accepts opaque BIGINT strings in admin responses and updates", () => {
    expect(
      AdminQuizDraftGenerationResponseSchema.safeParse({
        drafts: [
          {
            id: "42",
            quizType: "grammar",
            tag: "particle_object",
            difficulty: "beginner",
            questionEn: "Choose the correct particle.",
            sentenceKo: "저는 사과( ) 먹어요.",
            choices: [
              { text: "은", isCorrect: false },
              { text: "를", isCorrect: true },
              { text: "에", isCorrect: false },
              { text: "이", isCorrect: false },
            ],
            answerExplanationEn: "Use 를.",
          },
        ],
      }).success,
    ).toBe(true);
    expect(
      AdminQuizUpdateRequestSchema.safeParse({
        choices: [
          { text: "은", isCorrect: false, sortOrder: 0 },
          { text: "를", isCorrect: true, sortOrder: 1 },
          { text: "에", isCorrect: false, sortOrder: 2 },
          { text: "이", isCorrect: false, sortOrder: 3 },
        ],
      }).success,
    ).toBe(true);
    expect(
      AdminQuizUpdateResponseSchema.safeParse({
        quiz: { id: "42", status: "approved" },
      }).success,
    ).toBe(true);
    expect(
      AdminQuizDeleteResponseSchema.safeParse({ deletedQuizId: "42" }).success,
    ).toBe(true);
  });

  it("rejects draft responses without exactly one correct choice", () => {
    expect(
      AdminQuizDraftGenerationResponseSchema.safeParse({
        drafts: [
          {
            id: "42",
            quizType: "grammar",
            tag: "particle_object",
            difficulty: "beginner",
            questionEn: "Choose the correct particle.",
            sentenceKo: "저는 사과( ) 먹어요.",
            choices: [
              { text: "은", isCorrect: false },
              { text: "를", isCorrect: true },
              { text: "에", isCorrect: true },
              { text: "이", isCorrect: false },
            ],
            answerExplanationEn: "Use 를.",
          },
        ],
      }).success,
    ).toBe(false);
  });
});

describe("Spring quiz practice entity ids", () => {
  it("accepts opaque BIGINT strings for recommendations and attempts", () => {
    expect(
      QuizRecommendationResponseSchema.safeParse({
        quizzes: [
          {
            id: "42",
            quizType: "grammar",
            tag: "particle_object",
            difficulty: "beginner",
            questionEn: "Choose.",
            sentenceKo: "저는 물( ) 마셔요.",
            choices: [
              { id: "101", text: "은" },
              { id: "102", text: "을" },
              { id: "103", text: "에" },
              { id: "104", text: "이" },
            ],
            attemptCount: 0,
          },
        ],
        availableTags: ["particle_object"],
        activeTags: ["particle_object"],
        progress: {
          solvedCount: 0,
          totalCount: 1,
          attemptCount: 0,
          correctCount: 0,
        },
      }).success,
    ).toBe(true);
    expect(
      QuizAttemptRequestSchema.safeParse({
        quizId: "42",
        selectedChoiceId: "102",
      }).success,
    ).toBe(true);
    expect(
      QuizAttemptResponseSchema.safeParse({
        isCorrect: true,
        correctChoiceId: "102",
        explanationEn: "Use 을.",
      }).success,
    ).toBe(true);
  });
});
