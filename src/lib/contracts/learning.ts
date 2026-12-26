import { z } from "zod";
import {
  LearningCategories,
  LearningCategorySchema,
} from "./learning-categories";

export const LearningRhythmResponseSchema = z
  .object({
    timeZone: z.string().min(1),
    today: z.iso.date(),
    currentStreak: z.number().int().nonnegative(),
    days: z
      .array(z.object({ date: z.iso.date(), active: z.boolean() }))
      .length(7),
  })
  .superRefine((value, ctx) => {
    const today = Date.parse(`${value.today}T00:00:00Z`);
    if (
      value.days.some(
        (day, index) =>
          Date.parse(`${day.date}T00:00:00Z`) !==
          today - (6 - index) * 86_400_000,
      )
    ) {
      ctx.addIssue({
        code: "custom",
        path: ["days"],
        message: "Days must end today in consecutive order.",
      });
    }
  });

export type LearningRhythmResponse = z.infer<
  typeof LearningRhythmResponseSchema
>;

export const SkillStateSchema = z.enum([
  "not_enough_data",
  "needs_work",
  "improving",
  "strong",
]);

export const LearningSkillsResponseSchema = z.object({
  skills: z
    .array(
      z.object({
        category: LearningCategorySchema,
        state: SkillStateSchema,
        evidenceCount: z.number().int().min(0).max(10),
        correctCount: z.number().int().min(0).max(10),
        writingCount: z.number().int().nonnegative(),
        lastEvidenceAt: z.iso.datetime().nullable(),
      }),
    )
    .length(LearningCategories.length)
    .refine(
      (skills) =>
        new Set(skills.map(({ category }) => category)).size === skills.length,
      "Every category must appear once.",
    ),
});

/**
 * Every day with activity, in the time zone of the account. from is the first one, or
 * today without any. A backend older than this sends the last 371 days instead.
 */
export const LearningCalendarResponseSchema = z.object({
  timeZone: z.string().min(1),
  from: z.iso.date(),
  today: z.iso.date(),
  days: z.array(
    z.object({ date: z.iso.date(), count: z.number().int().positive() }),
  ),
});

export type SkillState = z.infer<typeof SkillStateSchema>;
export type LearningSkill = z.infer<
  typeof LearningSkillsResponseSchema
>["skills"][number];
export type LearningCalendarResponse = z.infer<
  typeof LearningCalendarResponseSchema
>;
