import { z } from "zod";

// Error codes returned by usage-metered endpoints (corrections and OCR).
// `daily_limit_reached` is the per-learner daily limit (HTTP 429).
// `usage_capacity_reached` is the service-wide daily AI budget (HTTP 503 with
// Retry-After) and is not caused by the learner's own usage.
// `rate_limited` is the short-term per-learner request rate (HTTP 429 with
// Retry-After); it clears within a minute.
export const UsageErrorCodes = [
  "daily_limit_reached",
  "usage_capacity_reached",
  "rate_limited",
] as const;

export const UsageErrorCodeSchema = z.enum(UsageErrorCodes);

export type UsageErrorCode = z.infer<typeof UsageErrorCodeSchema>;
