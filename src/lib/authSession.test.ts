import { describe, expect, it } from "vitest";
import { ApiRequestError } from "./api/client";
import { resolveAuthSession } from "./authSession";

describe("resolveAuthSession", () => {
  it("distinguishes authenticated and signed-out responses", async () => {
    const user = {
      id: "1",
      displayName: "Learner",
      level: "beginner" as const,
      timeZone: null,
      onboardingRequired: false,
    };

    await expect(resolveAuthSession(async () => ({ user }))).resolves.toEqual({
      status: "authenticated",
      user,
    });
    const newUser = { ...user, onboardingRequired: true };
    await expect(
      resolveAuthSession(async () => ({ user: newUser })),
    ).resolves.toEqual({ status: "onboarding-required", user: newUser });
    await expect(
      resolveAuthSession(async () => ({ user: null })),
    ).resolves.toEqual({
      status: "signed-out",
      user: null,
      message: null,
    });
  });

  it("treats a 401 that survived the refresh as signed out", async () => {
    await expect(
      resolveAuthSession(async () => {
        throw new ApiRequestError("Authentication required.", 401);
      }),
    ).resolves.toEqual({ status: "signed-out", user: null, message: null });
  });

  it("explains a session revoked for security", async () => {
    const message = "For your security, please sign in again.";
    await expect(
      resolveAuthSession(async () => {
        throw new ApiRequestError(message, 401, "session_revoked");
      }),
    ).resolves.toEqual({ status: "signed-out", user: null, message });
  });

  it.each([403, 500, 503])(
    "does not sign the user out on status %i",
    async (status) => {
      await expect(
        resolveAuthSession(async () => {
          throw new ApiRequestError("Request failed.", status);
        }),
      ).resolves.toMatchObject({ status: "unavailable" });
    },
  );

  it("keeps authentication failures separate from signed-out state", async () => {
    await expect(
      resolveAuthSession(async () => {
        throw new Error("Do not expose transport details.");
      }),
    ).resolves.toEqual({
      status: "unavailable",
      user: null,
      message: "Authentication is unavailable.",
    });
  });
});
