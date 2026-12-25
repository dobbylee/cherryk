// @vitest-environment jsdom

import { act, cleanup, renderHook, waitFor } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiRequestError } from "@/lib/api/client";
import { useAuthSession } from "./use-auth-session";

const mocks = vi.hoisted(() => ({
  fetchCurrentUser: vi.fn(),
  login: vi.fn(),
  logout: vi.fn(),
}));
vi.mock("@/lib/api/auth", () => mocks);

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
  beforeEach(() => vi.resetAllMocks());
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
