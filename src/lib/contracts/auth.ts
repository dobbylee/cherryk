import { z } from "zod";
import { EntityIdSchema, UserLevelSchema } from "./common";

export const AuthUserSchema = z.object({
  id: EntityIdSchema,
  displayName: z.string().nullable(),
  level: UserLevelSchema,
  // Defaults keep this client working with a backend that predates the fields.
  timeZone: z.string().nullable().default(null),
  onboardingRequired: z.boolean().default(false),
});

export const MeResponseSchema = z.object({
  user: AuthUserSchema.nullable(),
});

export type AuthUser = z.infer<typeof AuthUserSchema>;
export type MeResponse = z.infer<typeof MeResponseSchema>;
