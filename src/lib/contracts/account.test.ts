import { describe, expect, it } from "vitest";
import {
  AccountResponseSchema,
  AccountSessionsResponseSchema,
  AccountUpdateRequestSchema,
  OnboardingRequestSchema,
  OnboardingResponseSchema,
} from "./account";
import { MeResponseSchema } from "./auth";
import fixtures from "./fixtures/account.json";

describe("account contract fixtures", () => {
  it("accepts every valid request and response unchanged", () => {
    expect(fixtures.version).toBe(2);
    expect(AccountResponseSchema.parse(fixtures.accountResponse)).toEqual(
      fixtures.accountResponse,
    );
    for (const request of fixtures.accountUpdateRequests) {
      expect(AccountUpdateRequestSchema.parse(request)).toEqual(request);
    }
    expect(OnboardingRequestSchema.parse(fixtures.onboardingRequest)).toEqual(
      fixtures.onboardingRequest,
    );
    expect(OnboardingResponseSchema.parse(fixtures.onboardingResponse)).toEqual(
      fixtures.onboardingResponse,
    );
    expect(
      AccountSessionsResponseSchema.parse(fixtures.accountSessionsResponse),
    ).toEqual(fixtures.accountSessionsResponse);
  });

  it("answers onboarding with a body the me contract also accepts", () => {
    expect(MeResponseSchema.parse(fixtures.onboardingResponse)).toEqual(
      fixtures.onboardingResponse,
    );
  });

  it.each(fixtures.invalidAccountUpdateRequests)(
    "rejects the account update %j",
    (request) => {
      expect(AccountUpdateRequestSchema.safeParse(request).success).toBe(false);
    },
  );

  it.each(fixtures.invalidOnboardingRequests)(
    "rejects the onboarding request %j",
    (request) => {
      expect(OnboardingRequestSchema.safeParse(request).success).toBe(false);
    },
  );
});
