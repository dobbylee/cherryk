import {
  LearningCalendarResponseSchema,
  LearningMistakesResponseSchema,
  LearningRhythmResponseSchema,
  LearningSkillsResponseSchema,
} from "./learning";
import { describe, expect, it } from "vitest";
import fixtures from "./fixtures/api-v1.json";
import progress from "./fixtures/learning-progress.json";
import { MeResponseSchema } from "./auth";
import { ApiErrorSchema } from "./common";
import {
  CorrectionDetailResponseSchema,
  CorrectionHistoryResponseSchema,
  CorrectionInputSchema,
  CorrectionResponseSchema,
} from "./correction";
import { OCRExtractResponseSchema } from "./ocr";
import {
  AdminQuizClassificationRequestSchema,
  AdminQuizClassificationResponseSchema,
  AdminQuizDeleteResponseSchema,
  AdminQuizDraftGenerationResponseSchema,
  AdminQuizUpdateRequestSchema,
  AdminQuizUpdateResponseSchema,
  AdminUnclassifiedQuizzesResponseSchema,
  QuizAttemptRequestSchema,
  QuizAttemptResponseSchema,
  QuizDraftInputSchema,
  QuizRecommendationQuerySchema,
  QuizRecommendationResponseSchema,
} from "./quiz";

describe("Spring migration API fixtures", () => {
  it.each([
    ["learningSkillsResponse", LearningSkillsResponseSchema],
    ["learningMistakesResponse", LearningMistakesResponseSchema],
    ["learningCalendarResponse", LearningCalendarResponseSchema],
    ["correctionHistoryResponse", CorrectionHistoryResponseSchema],
    ["correctionDetailResponse", CorrectionDetailResponseSchema],
  ] as const)("%s is a valid progress example", (name, schema) => {
    expect(schema.parse(progress[name])).toEqual(progress[name]);
  });

  it("remain valid examples of every public v1 contract", () => {
    expect(fixtures.version).toBe(6);
    expect(
      LearningRhythmResponseSchema.parse(fixtures.learningRhythmResponse),
    ).toEqual(fixtures.learningRhythmResponse);
    expect(ApiErrorSchema.parse(fixtures.apiError)).toEqual(fixtures.apiError);
    expect(MeResponseSchema.parse(fixtures.meResponse)).toEqual(
      fixtures.meResponse,
    );
    // Backends that predate account profiles omit the last two fields.
    expect(
      MeResponseSchema.parse({
        user: { id: "1", displayName: "Cherry", level: "beginner" },
      }),
    ).toEqual({
      user: { ...fixtures.meResponse.user, timeZone: null },
    });
    expect(CorrectionInputSchema.parse(fixtures.correctionRequest)).toEqual(
      fixtures.correctionRequest,
    );
    expect(CorrectionResponseSchema.parse(fixtures.correctionResponse)).toEqual(
      fixtures.correctionResponse,
    );
    expect(OCRExtractResponseSchema.parse(fixtures.ocrResponse)).toEqual(
      fixtures.ocrResponse,
    );
    expect(
      QuizRecommendationQuerySchema.parse(fixtures.quizRecommendationQuery),
    ).toEqual(fixtures.quizRecommendationQuery);
    expect(
      QuizRecommendationResponseSchema.parse(
        fixtures.quizRecommendationResponse,
      ),
    ).toEqual(fixtures.quizRecommendationResponse);
    expect(QuizAttemptRequestSchema.parse(fixtures.quizAttemptRequest)).toEqual(
      fixtures.quizAttemptRequest,
    );
    expect(
      QuizAttemptResponseSchema.parse(fixtures.quizAttemptResponse),
    ).toEqual(fixtures.quizAttemptResponse);
    expect(QuizDraftInputSchema.parse(fixtures.adminQuizDraftRequest)).toEqual(
      fixtures.adminQuizDraftRequest,
    );
    expect(
      AdminQuizDraftGenerationResponseSchema.parse(
        fixtures.adminQuizDraftResponse,
      ),
    ).toEqual(fixtures.adminQuizDraftResponse);
    expect(
      AdminQuizUpdateRequestSchema.parse(fixtures.adminQuizUpdateRequest),
    ).toEqual(fixtures.adminQuizUpdateRequest);
    expect(
      AdminQuizUpdateResponseSchema.parse(fixtures.adminQuizUpdateResponse),
    ).toEqual(fixtures.adminQuizUpdateResponse);
    expect(
      AdminQuizDeleteResponseSchema.parse(fixtures.adminQuizDeleteResponse),
    ).toEqual(fixtures.adminQuizDeleteResponse);
    expect(
      QuizDraftInputSchema.parse(fixtures.adminQuizDetailDraftRequest),
    ).toEqual(fixtures.adminQuizDetailDraftRequest);
    expect(
      AdminQuizUpdateRequestSchema.parse(fixtures.adminQuizDetailUpdateRequest),
    ).toEqual(fixtures.adminQuizDetailUpdateRequest);
    expect(
      AdminUnclassifiedQuizzesResponseSchema.parse(
        fixtures.adminUnclassifiedQuizzesResponse,
      ),
    ).toEqual(fixtures.adminUnclassifiedQuizzesResponse);
    expect(
      AdminQuizClassificationRequestSchema.parse(
        fixtures.adminQuizClassificationRequest,
      ),
    ).toEqual(fixtures.adminQuizClassificationRequest);
    expect(
      AdminQuizClassificationResponseSchema.parse(
        fixtures.adminQuizClassificationResponse,
      ),
    ).toEqual(fixtures.adminQuizClassificationResponse);
  });
});
