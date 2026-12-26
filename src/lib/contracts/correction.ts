import { z } from "zod";
import { EntityIdSchema, UserLevelSchema } from "./common";
import { GrammarTagSchema } from "./grammar-tags";
import { LearningCategorySchema } from "./learning-categories";

export const CorrectionInputSchema = z.object({
  text: z.string().trim().min(1).max(4000),
  inputType: z.enum(["text", "image_ocr"]),
  level: UserLevelSchema,
  correctionStyle: z.literal("minimal"),
});

export const CorrectionMistakeSchema = z.object({
  tag: GrammarTagSchema,
  // Absent from a backend older than this field.
  category: LearningCategorySchema.optional(),
  originalPart: z.string(),
  correctedPart: z.string(),
  explanationEn: z.string(),
  severity: z.enum(["minor", "major"]),
});

const CorrectionContentSchema = z.object({
  correctedText: z.string(),
  explanationEn: z.string(),
  mistakes: z.array(CorrectionMistakeSchema),
});

export const CorrectionResponseSchema = CorrectionContentSchema.extend({
  correctionId: EntityIdSchema,
  originalText: z.string(),
  recommendedTags: z.array(GrammarTagSchema),
});

export const CorrectionHistoryResponseSchema = z.object({
  items: z.array(
    z.object({
      correctionId: EntityIdSchema,
      inputType: z.enum(["text", "image_ocr"]),
      preview: z.string(),
      mistakeCount: z.number().int().nonnegative(),
      categories: z.array(LearningCategorySchema),
      createdAt: z.iso.datetime(),
    }),
  ),
  nextCursor: z.string().min(1).nullable(),
});

export const CorrectionDetailResponseSchema = z.object({
  correctionId: EntityIdSchema,
  inputType: z.enum(["text", "image_ocr"]),
  originalText: z.string(),
  correctedText: z.string(),
  // Older rows can lack the explanations and the parts.
  explanationEn: z.string().nullable(),
  mistakes: z.array(
    z.object({
      category: LearningCategorySchema,
      originalPart: z.string().nullable(),
      correctedPart: z.string().nullable(),
      explanationEn: z.string().nullable(),
      severity: z.enum(["minor", "major"]),
    }),
  ),
  createdAt: z.iso.datetime(),
});

export type CorrectionSummary = z.infer<
  typeof CorrectionHistoryResponseSchema
>["items"][number];
export type CorrectionDetail = z.infer<typeof CorrectionDetailResponseSchema>;
export type CorrectionInput = z.infer<typeof CorrectionInputSchema>;
export type CorrectionResponse = z.infer<typeof CorrectionResponseSchema>;
