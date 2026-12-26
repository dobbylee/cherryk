import { z } from "zod";
import { AuthUserSchema } from "./auth";
import { EntityIdSchema, UserLevelSchema } from "./common";

// The backend decides which IANA names it supports and answers 400 to the rest.
const TimeZoneSchema = z.string().min(1);

export const AccountResponseSchema = z.object({
  displayName: z.string().nullable(),
  email: z.string().nullable(),
  image: z.string().nullable(),
  level: UserLevelSchema,
  timeZone: TimeZoneSchema.nullable(),
  createdAt: z.iso.datetime(),
});

export const AccountUpdateRequestSchema = z
  .object({
    // The account on the page, as in onboarding. Optional because pages that were open
    // before this field existed do not send it.
    userId: EntityIdSchema.optional(),
    level: UserLevelSchema.optional(),
    timeZone: TimeZoneSchema.optional(),
  })
  .refine(
    ({ level, timeZone }) => level !== undefined || timeZone !== undefined,
    { message: "Change at least one setting." },
  );

export const OnboardingRequestSchema = z.object({
  // The account on the page. If another one is signed in by now, the server answers
  // 409 account_changed and saves nothing.
  userId: EntityIdSchema,
  level: UserLevelSchema,
  timeZone: TimeZoneSchema,
  age: z.literal("14_or_older"),
});

export const OnboardingResponseSchema = z.object({
  user: AuthUserSchema.extend({
    timeZone: TimeZoneSchema,
    onboardingRequired: z.literal(false),
  }),
});

/** Most recently used first. `current` marks the device that sent the request. */
export const AccountSessionsResponseSchema = z.object({
  sessions: z.array(
    z.object({
      id: EntityIdSchema,
      deviceName: z.string().min(1),
      createdAt: z.iso.datetime(),
      lastUsedAt: z.iso.datetime(),
      current: z.boolean(),
    }),
  ),
});

export type AccountResponse = z.infer<typeof AccountResponseSchema>;
export type AccountUpdateRequest = z.infer<typeof AccountUpdateRequestSchema>;
export type OnboardingRequest = z.infer<typeof OnboardingRequestSchema>;
export type OnboardingResponse = z.infer<typeof OnboardingResponseSchema>;
export type AccountSessionsResponse = z.infer<
  typeof AccountSessionsResponseSchema
>;
