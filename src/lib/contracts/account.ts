import { z } from "zod";
import { AuthUserSchema } from "./auth";
import { UserLevelSchema } from "./common";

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
    level: UserLevelSchema.optional(),
    timeZone: TimeZoneSchema.optional(),
  })
  .refine(
    ({ level, timeZone }) => level !== undefined || timeZone !== undefined,
    { message: "Change at least one setting." },
  );

export const OnboardingRequestSchema = z.object({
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

export type AccountResponse = z.infer<typeof AccountResponseSchema>;
export type AccountUpdateRequest = z.infer<typeof AccountUpdateRequestSchema>;
export type OnboardingRequest = z.infer<typeof OnboardingRequestSchema>;
export type OnboardingResponse = z.infer<typeof OnboardingResponseSchema>;
