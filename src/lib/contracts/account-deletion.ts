import { z } from "zod";
import { EntityIdSchema } from "./common";

// Tabs share cookies, so another tab may have signed in with a different account.
// userId names the account this screen shows (`user.id` of the me response). If it
// is not the signed-in one, the answer is 409 `account_changed` and nothing is
// deleted. A missing or malformed field is a 400.
//
// A 204 means deleted. A 500 means the outcome is unknown: the account may or may
// not be gone, and the next request shows which.
export const AccountDeletionRequestSchema = z.object({
  confirmation: z.literal("DELETE"),
  userId: EntityIdSchema,
});

export type AccountDeletionRequest = z.infer<
  typeof AccountDeletionRequestSchema
>;
