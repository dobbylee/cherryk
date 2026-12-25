import { z } from "zod";
import { EntityIdSchema, UserLevelSchema } from "./common";
import { DetailTagSchema, ErrorPatternSchema } from "./detail-tags";
import { GrammarTagSchema, GrammarTags } from "./grammar-tags";
import { LearningCategorySchema } from "./learning-categories";

export const QuizStatusSchema = z.enum(["draft", "approved"]);
export const QuizTypeSchema = z.enum(["grammar", "vocabulary"]);
export const QuizRejectionReasons = [
  "wrong_answer",
  "multiple_correct",
  "unnatural",
  "duplicate",
  "level_mismatch",
  "off_target",
  "other",
] as const;
export const QuizRejectionReasonSchema = z.enum(QuizRejectionReasons);

export const QuizDraftInputSchema = z
  .object({
    quizType: QuizTypeSchema,
    tag: GrammarTagSchema.optional(),
    detailTag: DetailTagSchema.optional(),
    errorPattern: ErrorPatternSchema.optional(),
    difficulty: UserLevelSchema,
    count: z.number().int().min(1).max(20),
    instruction: z.string().trim().max(1000).optional(),
  })
  .superRefine((value, ctx) => {
    if (!value.tag && !value.detailTag) {
      ctx.addIssue({
        code: "custom",
        path: ["detailTag"],
        message: "Quiz drafts need a tag or a detail tag.",
      });
    }
    if (value.errorPattern && !value.detailTag) {
      ctx.addIssue({
        code: "custom",
        path: ["errorPattern"],
        message: "An error pattern needs a detail tag.",
      });
    }
    if (
      value.quizType === "vocabulary" &&
      ((value.tag && value.tag !== "word_choice") ||
        (value.detailTag && value.detailTag !== "word_meaning"))
    ) {
      ctx.addIssue({
        code: "custom",
        path: ["tag"],
        message: "Vocabulary quizzes must test word meaning.",
      });
    }
  });

export const QuizChoiceDraftSchema = z.object({
  text: z.string().trim().min(1),
  isCorrect: z.boolean(),
});

export const QuizDraftQuestionSchema = z.object({
  quizType: QuizTypeSchema,
  tag: GrammarTagSchema,
  difficulty: UserLevelSchema,
  questionEn: z.string().trim().min(1),
  sentenceKo: z.string().trim().min(1).nullable(),
  choices: z.array(QuizChoiceDraftSchema).length(4),
  answerExplanationEn: z.string().trim().min(1),
});

export const QuizRecommendationQuerySchema = z.object({
  quizType: QuizTypeSchema.default("grammar"),
  tags: z.array(GrammarTagSchema).max(GrammarTags.length).default([]),
});

export const RecommendedQuizChoiceSchema = z.object({
  id: EntityIdSchema,
  text: z.string().trim().min(1),
});

export const RecommendedQuizSchema = z.object({
  id: EntityIdSchema,
  quizType: QuizTypeSchema,
  tag: GrammarTagSchema,
  // Absent from a backend older than this field.
  category: LearningCategorySchema.optional(),
  difficulty: UserLevelSchema,
  questionEn: z.string().trim().min(1),
  sentenceKo: z.string().trim().min(1).nullable(),
  choices: z.array(RecommendedQuizChoiceSchema).length(4),
});

export const QuizPracticeItemSchema = RecommendedQuizSchema.extend({
  attemptCount: z.number().int().nonnegative(),
}).superRefine((value, ctx) => {
  if (value.quizType === "grammar" && value.sentenceKo === null) {
    ctx.addIssue({
      code: "custom",
      path: ["sentenceKo"],
      message: "Grammar quizzes must include a Korean sentence.",
    });
  }
  if (
    value.quizType === "vocabulary" &&
    (value.tag !== "word_choice" || value.sentenceKo !== null)
  ) {
    ctx.addIssue({
      code: "custom",
      path: ["quizType"],
      message:
        "Vocabulary quizzes must use word_choice without a Korean sentence.",
    });
  }
});

export const QuizProgressSchema = z
  .object({
    solvedCount: z.number().int().nonnegative(),
    totalCount: z.number().int().nonnegative(),
    attemptCount: z.number().int().nonnegative(),
    correctCount: z.number().int().nonnegative(),
  })
  .superRefine((value, ctx) => {
    if (value.solvedCount > value.totalCount) {
      ctx.addIssue({
        code: "custom",
        path: ["solvedCount"],
        message: "Solved quiz count cannot exceed the approved quiz count.",
      });
    }

    if (value.correctCount > value.attemptCount) {
      ctx.addIssue({
        code: "custom",
        path: ["correctCount"],
        message: "Correct attempt count cannot exceed the attempt count.",
      });
    }
  });

export const QuizRecommendationResponseSchema = z.object({
  quizzes: z.array(QuizPracticeItemSchema).max(5),
  availableTags: z.array(GrammarTagSchema),
  activeTags: z.array(GrammarTagSchema),
  progress: QuizProgressSchema,
});

export const QuizAttemptRequestSchema = z.object({
  quizId: EntityIdSchema,
  selectedChoiceId: EntityIdSchema,
});

export const QuizAttemptResponseSchema = z.object({
  isCorrect: z.boolean(),
  correctChoiceId: EntityIdSchema,
  explanationEn: z.string().trim().min(1),
});

export const AdminQuizDraftChoiceSchema = QuizChoiceDraftSchema;

export const AdminQuizTagCountSchema = z
  .object({
    tag: GrammarTagSchema,
    totalCount: z.number().int().nonnegative(),
    approvedCount: z.number().int().nonnegative(),
    draftCount: z.number().int().nonnegative(),
  })
  .superRefine((value, ctx) => {
    if (value.totalCount !== value.approvedCount + value.draftCount) {
      ctx.addIssue({
        code: "custom",
        path: ["totalCount"],
        message: "Quiz tag total must equal approved plus draft counts.",
      });
    }
  });

export const AdminQuizTagCountsResponseSchema = z
  .object({
    tagCounts: z.array(AdminQuizTagCountSchema).length(GrammarTags.length),
  })
  .superRefine((value, ctx) => {
    const tags = new Set(value.tagCounts.map((count) => count.tag));
    if (tags.size !== GrammarTags.length) {
      ctx.addIssue({
        code: "custom",
        path: ["tagCounts"],
        message: "Quiz tag counts must include every tag exactly once.",
      });
    }
  });

// The detail tag and error pattern are absent when the server does not know them.
export const AdminQuizDraftSchema = QuizDraftQuestionSchema.extend({
  id: EntityIdSchema,
  detailTag: DetailTagSchema.optional(),
  errorPattern: ErrorPatternSchema.optional(),
});

export const AdminQuizDraftGenerationResponseSchema = z
  .object({
    drafts: z.array(AdminQuizDraftSchema),
  })
  .superRefine((value, ctx) => {
    value.drafts.forEach((draft, index) => {
      if (
        (draft.quizType === "grammar" && draft.sentenceKo === null) ||
        (draft.quizType === "vocabulary" &&
          (draft.tag !== "word_choice" || draft.sentenceKo !== null))
      ) {
        ctx.addIssue({
          code: "custom",
          path: ["drafts", index, "quizType"],
          message: "Quiz draft content does not match its quiz type.",
        });
      }
      const correctCount = draft.choices.filter(
        (choice) => choice.isCorrect,
      ).length;
      if (correctCount !== 1) {
        ctx.addIssue({
          code: "custom",
          path: ["drafts", index, "choices"],
          message: "Quiz drafts must have exactly one correct choice.",
        });
      }
    });
  });

export const AdminQuizChoiceUpdateSchema = z
  .object({
    text: z.string().trim().min(1),
    isCorrect: z.boolean(),
    sortOrder: z.number().int().min(0).max(3),
  })
  .strict();

export const AdminQuizUpdateRequestSchema = z
  .object({
    tag: GrammarTagSchema.optional(),
    difficulty: UserLevelSchema.optional(),
    questionEn: z.string().trim().min(1).optional(),
    sentenceKo: z.string().trim().min(1).optional(),
    choices: z.array(AdminQuizChoiceUpdateSchema).length(4).optional(),
    answerExplanationEn: z.string().trim().min(1).optional(),
    status: QuizStatusSchema.optional(),
    detailTag: DetailTagSchema.optional(),
    errorPattern: ErrorPatternSchema.optional(),
  })
  .superRefine((value, ctx) => {
    if (Object.keys(value).length === 0) {
      ctx.addIssue({
        code: "custom",
        message: "Quiz update request must include at least one change.",
      });
    }

    if (value.choices) {
      const correctCount = value.choices.filter(
        (choice) => choice.isCorrect,
      ).length;
      if (correctCount !== 1) {
        ctx.addIssue({
          code: "custom",
          path: ["choices"],
          message: "Quiz updates must have exactly one correct choice.",
        });
      }

      const sortOrders = new Set(
        value.choices.map((choice) => choice.sortOrder),
      );
      if (sortOrders.size !== value.choices.length) {
        ctx.addIssue({
          code: "custom",
          path: ["choices"],
          message: "Quiz update choices must have unique sortOrder values.",
        });
      }
    }
  });

export const AdminQuizUpdateResponseSchema = z.object({
  quiz: z.object({
    id: EntityIdSchema,
    status: QuizStatusSchema,
  }),
});

export const AdminQuizDeleteResponseSchema = z.object({
  deletedQuizId: EntityIdSchema,
});

export const AdminUnclassifiedQuizSchema = QuizDraftQuestionSchema.extend({
  id: EntityIdSchema,
  category: LearningCategorySchema,
  errorPattern: ErrorPatternSchema.optional(),
});

export const AdminUnclassifiedQuizzesResponseSchema = z.object({
  quizzes: z.array(AdminUnclassifiedQuizSchema),
  nextCursor: z.string().min(1).nullable(),
});

export const AdminQuizClassificationRequestSchema = z.object({
  detailTag: DetailTagSchema,
  errorPattern: ErrorPatternSchema.optional(),
});

export const AdminQuizClassificationResponseSchema = z.object({
  quiz: z.object({
    id: EntityIdSchema,
    category: LearningCategorySchema,
    detailTag: DetailTagSchema,
    errorPattern: ErrorPatternSchema.optional(),
  }),
});

export type QuizStatus = z.infer<typeof QuizStatusSchema>;
export type QuizType = z.infer<typeof QuizTypeSchema>;
export type QuizRejectionReason = z.infer<typeof QuizRejectionReasonSchema>;
export type QuizDraftInput = z.infer<typeof QuizDraftInputSchema>;
export type QuizRecommendationQuery = z.infer<
  typeof QuizRecommendationQuerySchema
>;
export type RecommendedQuiz = z.infer<typeof RecommendedQuizSchema>;
export type QuizPracticeItem = z.infer<typeof QuizPracticeItemSchema>;
export type QuizProgress = z.infer<typeof QuizProgressSchema>;
export type QuizRecommendationResponse = z.infer<
  typeof QuizRecommendationResponseSchema
>;
export type QuizAttemptRequest = z.infer<typeof QuizAttemptRequestSchema>;
export type QuizAttemptResponse = z.infer<typeof QuizAttemptResponseSchema>;
export type AdminQuizDraft = z.infer<typeof AdminQuizDraftSchema>;
export type AdminQuizTagCount = z.infer<typeof AdminQuizTagCountSchema>;
export type AdminQuizTagCountsResponse = z.infer<
  typeof AdminQuizTagCountsResponseSchema
>;
export type AdminQuizDraftGenerationResponse = z.infer<
  typeof AdminQuizDraftGenerationResponseSchema
>;
export type AdminQuizUpdateRequest = z.infer<
  typeof AdminQuizUpdateRequestSchema
>;
export type AdminQuizUpdateResponse = z.infer<
  typeof AdminQuizUpdateResponseSchema
>;
export type AdminQuizDeleteResponse = z.infer<
  typeof AdminQuizDeleteResponseSchema
>;
export type AdminUnclassifiedQuiz = z.infer<typeof AdminUnclassifiedQuizSchema>;
export type AdminUnclassifiedQuizzesResponse = z.infer<
  typeof AdminUnclassifiedQuizzesResponseSchema
>;
export type AdminQuizClassificationRequest = z.infer<
  typeof AdminQuizClassificationRequestSchema
>;
