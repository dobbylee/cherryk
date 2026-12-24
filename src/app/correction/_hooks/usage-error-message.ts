import { ApiRequestError } from "@/lib/api/client";
import { UsageErrorCodeSchema } from "@/lib/contracts/usage";

export type MeteredFeature = "correction" | "ocr";

const capacityMessages: Record<MeteredFeature, string> = {
  correction:
    "CherryK has reached today's correction capacity for all learners. Your own daily limit is not used up. Please try again later.",
  ocr: "CherryK has reached today's photo upload capacity for all learners. You can still type your Korean text, or try again later.",
};

const rateLimitMessages: Record<MeteredFeature, string> = {
  correction:
    "You're sending corrections a little too quickly. Please wait a minute and try again.",
  ocr: "You're uploading photos a little too quickly. Please wait a minute and try again.",
};

// Maps usage-metering errors to learner-facing copy. Other errors keep the
// server message, matching the existing error handling on this screen.
export function describeRequestError(
  error: unknown,
  feature: MeteredFeature,
  fallback: string,
): string {
  if (error instanceof ApiRequestError) {
    const code = UsageErrorCodeSchema.safeParse(error.code);
    if (code.success && code.data === "usage_capacity_reached") {
      return capacityMessages[feature];
    }
    if (code.success && code.data === "rate_limited") {
      return rateLimitMessages[feature];
    }
  }
  return error instanceof Error ? error.message : fallback;
}
