import { describe, expect, it } from "vitest";
import { ApiErrorSchema } from "./common";
import fixtures from "./fixtures/usage-errors.json";
import { UsageErrorCodeSchema, UsageErrorCodes } from "./usage";

describe("usage error contract fixtures", () => {
  const cases = Object.entries(fixtures).filter(
    (entry): entry is [string, (typeof fixtures)["dailyLimitReached"]] =>
      entry[0] !== "version",
  );

  it("covers every usage error code with a valid API error body", () => {
    expect(fixtures.version).toBe(1);
    expect(cases.map(([, fixture]) => fixture.body.error.code).sort()).toEqual(
      [...UsageErrorCodes].sort(),
    );
    for (const [, fixture] of cases) {
      expect(ApiErrorSchema.parse(fixture.body)).toEqual(fixture.body);
      expect(UsageErrorCodeSchema.parse(fixture.body.error.code)).toBe(
        fixture.body.error.code,
      );
    }
  });

  it("separates learner limits from service capacity", () => {
    expect(fixtures.dailyLimitReached.status).toBe(429);
    expect(fixtures.dailyLimitReached.retryAfter).toBe(false);
    expect(fixtures.usageCapacityReached.status).toBe(503);
    expect(fixtures.usageCapacityReached.retryAfter).toBe(true);
    expect(fixtures.rateLimited.status).toBe(429);
    expect(fixtures.rateLimited.retryAfter).toBe(true);
  });
});
