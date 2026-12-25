// @vitest-environment jsdom

import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
} from "@testing-library/react";
import { StrictMode } from "react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { RefreshOutcome } from "@/lib/api/sessionRefresh";

const mocks = vi.hoisted(() => ({
  redirect: vi.fn(),
  refresh: vi.fn(),
  refreshSession: vi.fn(),
  requireAdminAccount: vi.fn(),
}));

vi.mock("server-only", () => ({}));
vi.mock("next/headers", () => ({ headers: async () => new Headers() }));
vi.mock("next/navigation", () => {
  const router = { refresh: mocks.refresh };
  return { redirect: mocks.redirect, useRouter: () => router };
});
vi.mock("@/lib/api/sessionRefresh", () => ({
  refreshSession: mocks.refreshSession,
}));
vi.mock("@/lib/api/adminAccess", async (importOriginal) => ({
  ...(await importOriginal<typeof import("@/lib/api/adminAccess")>()),
  requireAdminAccount: mocks.requireAdminAccount,
}));

import { AdminAuthError } from "@/lib/api/adminAccess";
import AdminQuizzesLayout from "./layout";

const signInMessage = "Sign in with an approved Google account to continue.";

async function renderLayout() {
  return render(
    await AdminQuizzesLayout({ children: <p>Admin workspace</p> }),
    { wrapper: StrictMode },
  );
}

function deny(code: AdminAuthError["code"]) {
  mocks.requireAdminAccount.mockRejectedValue(new AdminAuthError(code, code));
}

describe("AdminQuizzesLayout", () => {
  beforeEach(() => vi.resetAllMocks());
  afterEach(cleanup);

  it("renders the workspace for an administrator", async () => {
    await renderLayout();
    expect(screen.getByText("Admin workspace")).toBeTruthy();
    expect(mocks.refreshSession).not.toHaveBeenCalled();
  });

  it.each([
    ["unauthorized", signInMessage],
    ["forbidden", "This Google account does not have admin access."],
  ] as const)("explains %s without refreshing", async (code, message) => {
    deny(code);
    await renderLayout();
    expect(screen.getByText(message)).toBeTruthy();
    expect(screen.queryByText("Admin workspace")).toBeNull();
    expect(mocks.refreshSession).not.toHaveBeenCalled();
  });

  it("sends an administrator without onboarding there", async () => {
    deny("onboarding_required");
    mocks.redirect.mockImplementation(() => {
      throw new Error("NEXT_REDIRECT");
    });
    const error = vi.spyOn(console, "error").mockImplementation(() => {});
    await expect(renderLayout()).rejects.toThrow("NEXT_REDIRECT");
    error.mockRestore();
    expect(mocks.redirect).toHaveBeenCalledWith("/onboarding");
  });

  it("does not present a backend failure as an access decision", async () => {
    mocks.requireAdminAccount.mockRejectedValue(new Error("status 503"));
    await expect(renderLayout()).rejects.toThrow("status 503");
  });

  it("asks for sign-in when the server still answers 401 after one refresh", async () => {
    deny("session_expired");
    let finish!: (outcome: RefreshOutcome) => void;
    mocks.refreshSession.mockReturnValue(
      new Promise<RefreshOutcome>((resolve) => (finish = resolve)),
    );
    const view = await renderLayout();
    const liveRegion = screen.getByRole("status");
    expect(liveRegion.textContent).toBe("Checking your sign-in...");

    await act(async () => finish("renewed"));
    expect(mocks.refresh).toHaveBeenCalledOnce();

    const attempts = mocks.refreshSession.mock.calls.length;
    view.rerender(
      await AdminQuizzesLayout({ children: <p>Admin workspace</p> }),
    );
    expect(screen.getByRole("status")).toBe(liveRegion);
    expect(liveRegion.textContent).toBe(signInMessage);
    expect(mocks.refreshSession).toHaveBeenCalledTimes(attempts);
    expect(mocks.refresh).toHaveBeenCalledOnce();
  });

  it.each([
    ["signed-out", signInMessage],
    ["revoked", "For your security, please sign in again."],
  ] as const)("asks for sign-in when %s", async (outcome, message) => {
    deny("session_expired");
    mocks.refreshSession.mockResolvedValue(outcome);
    await renderLayout();
    const liveRegion = screen.getByRole("status");
    expect(liveRegion.textContent).toBe("Checking your sign-in...");
    expect(await screen.findByText(message)).toBe(liveRegion);
    expect(mocks.refresh).not.toHaveBeenCalled();
  });

  it("offers a retry when the refresh is unavailable", async () => {
    deny("session_expired");
    mocks.refreshSession.mockResolvedValue("unavailable");
    await renderLayout();
    const retry = await screen.findByRole("button", { name: "Try again" });
    expect(screen.queryByText(signInMessage)).toBeNull();

    mocks.refreshSession.mockResolvedValue("renewed");
    await act(async () => fireEvent.click(retry));
    expect(mocks.refresh).toHaveBeenCalledOnce();
  });
});
