import { z } from "zod";

// Error codes returned by usage-metered endpoints (corrections and OCR).
// `daily_limit_reached` is the per-learner daily limit (HTTP 429).
// `usage_capacity_reached` is the service-wide daily AI budget (HTTP 503 with
// Retry-After) and is not caused by the learner's own usage.
export const UsageErrorCodes = [
  "daily_limit_reached",
  "usage_capacity_reached",
] as const;

export const UsageErrorCodeSchema = z.enum(UsageErrorCodes);

export type UsageErrorCode = z.infer<typeof UsageErrorCodeSchema>;
