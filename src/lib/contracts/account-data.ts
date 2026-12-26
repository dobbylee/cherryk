import { z } from "zod";
import { EntityIdSchema, UserLevelSchema } from "./common";
import { GrammarTagSchema } from "./grammar-tags";
import { LearningCategorySchema } from "./learning-categories";
import { QuizTypeSchema } from "./quiz";

const TimeSchema = z.iso.datetime();
const UsageFeatureSchema = z.string().min(1);

// The file served by POST /api/v1/account/export. The web client saves it as it
// is and only checks that the JSON is complete, because a proxy can end a broken
// off response as if all of it had arrived. Strict, so that a field the backend starts to
// send has to be added here on purpose.
export const AccountDataFileSchema = z.strictObject({
  schemaVersion: z.literal(1),
  exportedAt: TimeSchema,
  account: z.strictObject({
    id: EntityIdSchema,
    displayName: z.string().nullable(),
    email: z.string().nullable(),
    emailVerified: z.boolean(),
    image: z.string().nullable(),
    level: UserLevelSchema,
    explanationLanguage: z.string(),
    timeZone: z.string().nullable(),
    ageConfirmedAt: TimeSchema.nullable(),
    createdAt: TimeSchema,
    updatedAt: TimeSchema,
    lastActiveAt: TimeSchema.nullable(),
  }),
  identities: z.array(
    z.strictObject({
      issuer: z.string(),
      subject: z.string(),
      createdAt: TimeSchema,
    }),
  ),
  roles: z.array(
    z.strictObject({
      role: z.string(),
      grantedAt: TimeSchema,
      revokedAt: TimeSchema.nullable(),
    }),
  ),
  devices: z.array(
    z.strictObject({
      id: EntityIdSchema,
      deviceName: z.string(),
      loginMethod: z.enum(["google", "local"]),
      createdAt: TimeSchema,
      lastUsedAt: TimeSchema,
      expiresAt: TimeSchema,
    }),
  ),
  securityEvents: z.array(
    z.strictObject({
      type: z.string(),
      // Names a device that may have signed out since.
      deviceId: EntityIdSchema.nullable(),
      occurredAt: TimeSchema,
    }),
  ),
  corrections: z.array(
    z.strictObject({
      id: EntityIdSchema,
      inputType: z.enum(["text", "image_ocr"]),
      originalText: z.string(),
      correctedText: z.string(),
      naturalText: z.string().nullable(),
      explanationEn: z.string().nullable(),
      createdAt: TimeSchema,
      mistakes: z.array(
        z.strictObject({
          tag: GrammarTagSchema,
          category: LearningCategorySchema,
          originalPart: z.string().nullable(),
          correctedPart: z.string().nullable(),
          explanationEn: z.string().nullable(),
          severity: z.enum(["minor", "major"]),
        }),
      ),
    }),
  ),
  // Holds only the choice the learner picked. The other choices and the answer
  // explanation could reveal the right answer of a quiz they may still practice.
  quizAttempts: z.array(
    z.strictObject({
      id: EntityIdSchema,
      quizId: EntityIdSchema,
      quizType: QuizTypeSchema,
      tag: GrammarTagSchema,
      category: LearningCategorySchema,
      difficulty: UserLevelSchema,
      questionEn: z.string(),
      sentenceKo: z.string().nullable(),
      selectedChoice: z.string(),
      isCorrect: z.boolean(),
      attemptedAt: TimeSchema,
    }),
  ),
  tagStats: z.array(
    z.strictObject({
      tag: GrammarTagSchema,
      count: z.number().int().nonnegative(),
      lastSeenAt: TimeSchema,
    }),
  ),
  learningActivities: z.array(
    z.strictObject({
      correctionId: EntityIdSchema.nullable(),
      quizAttemptId: EntityIdSchema.nullable(),
      occurredAt: TimeSchema,
      // The learner's date then. Null if it is still counted in the current time zone.
      localDate: z.iso.date().nullable(),
      timeZone: z.string().nullable(),
    }),
  ),
  dailyUsage: z.array(
    z.strictObject({
      date: z.iso.date(),
      feature: UsageFeatureSchema,
      units: z.number().int().nonnegative(),
      updatedAt: TimeSchema,
    }),
  ),
  usageRequests: z.array(
    z.strictObject({
      date: z.iso.date(),
      feature: UsageFeatureSchema,
      units: z.number().int().positive(),
      status: z.enum(["reserved", "committed", "released"]),
      createdAt: TimeSchema,
      updatedAt: TimeSchema,
    }),
  ),
});

export type AccountDataFile = z.infer<typeof AccountDataFileSchema>;
