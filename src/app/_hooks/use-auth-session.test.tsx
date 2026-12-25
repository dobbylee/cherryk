// @vitest-environment jsdom

import { act, cleanup, renderHook, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiRequestError } from "@/lib/api/client";
import { setAccountChangedNotice, useAuthSession } from "./use-auth-session";

const mocks = vi.hoisted(() => ({
  fetchCurrentUser: vi.fn(),
  login: vi.fn(),
  logout: vi.fn(),
}));
const navigation = vi.hoisted(() => ({ pathname: "/", replace: vi.fn() }));
vi.mock("@/lib/api/auth", () => mocks);
vi.mock("next/navigation", () => {
  const router = { replace: navigation.replace };
  return {
    usePathname: () => navigation.pathname,
    useRouter: () => router,
  };
});

const user = {
  id: "1",
  displayName: "Learner",
  level: "beginner",
  timeZone: null,
  onboardingRequired: false,
};

async function renderSettled() {
  const view = renderHook(() => useAuthSession());
  await waitFor(() => expect(view.result.current.status).not.toBe("loading"));
  return view;
}

describe("useAuthSession", () => {
  beforeEach(() => {
    vi.resetAllMocks();
    navigation.pathname = "/";
  });
  afterEach(cleanup);

  it.each([
    ["a guest", async () => ({ user: null }), "signed-out"],
    ["a user", async () => ({ user }), "authenticated"],
    [
      "a final 401",
      async () => {
        throw new ApiRequestError("Authentication required.", 401);
      },
      "signed-out",
    ],
    [
      "an unavailable backend",
      async () => {
        throw new ApiRequestError("Try again.", 503, "auth_unavailable");
      },
      "unavailable",
    ],
    [
      "a network error",
      async () => {
        throw new TypeError("Failed to fetch");
      },
      "unavailable",
    ],
  ])("resolves %s", async (_name, fetchCurrentUser, status) => {
    mocks.fetchCurrentUser.mockImplementation(fetchCurrentUser);
    const { result } = await renderSettled();
    expect(result.current.status).toBe(status);
  });

  it.each([
    ["/", 1],
    ["/onboarding", 0],
  ])(
    "holds back a user who must finish onboarding on %s",
    async (path, moves) => {
      navigation.pathname = path;
      mocks.fetchCurrentUser.mockResolvedValue({
        user: { ...user, onboardingRequired: true },
      });
      const { result } = await renderSettled();
      expect(result.current).toMatchObject({
        status: "onboarding-required",
        user: null,
        onboardingUser: { id: "1" },
      });
      expect(navigation.replace.mock.calls).toEqual(
        Array.from({ length: moves }, () => ["/onboarding"]),
      );
    },
  );

  it("ends the session only for a 401", async () => {
    mocks.fetchCurrentUser.mockResolvedValue({ user });
    const { result } = await renderSettled();
    for (const error of [
      new ApiRequestError("Forbidden.", 403),
      new ApiRequestError("Unavailable.", 503),
      new TypeError("Failed to fetch"),
    ]) {
      act(() => expect(result.current.endSessionOn401(error)).toBe(false));
    }
    expect(result.current.status).toBe("authenticated");

    act(() => {
      result.current.endSessionOn401(new ApiRequestError("Sign in.", 401));
    });
    expect(result.current).toMatchObject({ status: "signed-out", user: null });
  });

  it("carries an account change across the redirect to onboarding, once", async () => {
    mocks.fetchCurrentUser.mockResolvedValue({
      user: { ...user, onboardingRequired: true },
    });
    setAccountChangedNotice("Nothing was saved.");
    (await renderSettled()).unmount();

    navigation.pathname = "/onboarding";
    const onboarding = await renderSettled();
    expect(onboarding.result.current).toMatchObject({
      message:
        "This browser is now signed in to a different account. Nothing was saved.",
      messageTone: "neutral",
    });
    await act(() => onboarding.result.current.refresh());
    expect(onboarding.result.current.message).toBeNull();
  });

  it.each([
    ["no user", async () => ({ user: null }), "Result unknown.", "neutral"],
    [
      "a revoked session",
      async () => {
        throw new ApiRequestError("Please sign in.", 401, "session_revoked");
      },
      "Please sign in. Result unknown.",
      "error",
    ],
  ])(
    "keeps only the result of an account change that ends with %s",
    async (_name, fetchCurrentUser, message, messageTone) => {
      setAccountChangedNotice("Result unknown.");
      mocks.fetchCurrentUser.mockImplementation(fetchCurrentUser);
      const page = await renderSettled();
      expect(page.result.current).toMatchObject({
        status: "signed-out",
        message,
        messageTone,
      });
      page.unmount();

      mocks.fetchCurrentUser.mockResolvedValue({ user: null });
      const home = await renderSettled();
      expect(home.result.current.message).toBe(message);
      // Leaves no notice behind for the next test.
      mocks.fetchCurrentUser.mockResolvedValue({ user });
      await act(() => home.result.current.refresh());
    },
  );

  it("keeps the revoked-session reason for the page the user lands on", async () => {
    const message = "For your security, please sign in again.";
    mocks.fetchCurrentUser.mockRejectedValueOnce(
      new ApiRequestError(message, 401, "session_revoked"),
    );
    const protectedPage = await renderSettled();
    protectedPage.unmount();

    mocks.fetchCurrentUser.mockResolvedValue({ user: null });
    const home = await renderSettled();
    expect(home.result.current).toMatchObject({
      status: "signed-out",
      message,
    });

    mocks.fetchCurrentUser.mockResolvedValue({ user });
    await act(() => home.result.current.refresh());
    expect(home.result.current.message).toBeNull();
    mocks.logout.mockResolvedValue(undefined);
    await act(async () => {
      await home.result.current.signOut();
    });
    expect(home.result.current).toMatchObject({
      status: "signed-out",
      message: null,
    });
  });
});
