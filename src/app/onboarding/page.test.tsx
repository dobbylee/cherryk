// @vitest-environment jsdom

import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import fixtures from "@/lib/contracts/fixtures/account.json";
import OnboardingPage from "./page";

const mocks = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock("next/navigation", () => {
  const router = { replace: mocks.replace };
  return { usePathname: () => "/onboarding", useRouter: () => router };
});

const newUser = {
  id: "1",
  displayName: "Learner",
  level: "lower_intermediate",
  timeZone: null,
  onboardingRequired: true,
};
const ME = "GET /api/v1/auth/me";
const ONBOARDING = "POST /api/v1/account/onboarding";
const DELETION = "POST /api/v1/account/deletion";
const LOGOUT = "POST /api/auth/logout";

let answers: Record<string, () => Response>;
let requests: { route: string; body: unknown }[];

const noContent = () => new Response(null, { status: 204 });
const failure = (status: number) => () =>
  Response.json({ error: { code: "error", message: "Failed." } }, { status });
const requestsTo = (route: string) =>
  requests.filter((request) => request.route === route);

async function openForm() {
  render(<OnboardingPage />);
  await screen.findByRole("heading", { name: "Welcome, Learner" });
}
function choose(name: string | RegExp) {
  fireEvent.click(screen.getByRole("radio", { name }));
}
function press(name: string) {
  fireEvent.click(screen.getByRole("button", { name }));
}

describe("OnboardingPage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    requests = [];
    answers = {
      [ME]: () => Response.json({ user: newUser }),
      [ONBOARDING]: () => Response.json(fixtures.onboardingResponse),
      [DELETION]: noContent,
      [LOGOUT]: noContent,
      "POST /api/auth/refresh": failure(401),
    };
    vi.stubGlobal("fetch", async (path: string, init?: RequestInit) => {
      const route = `${init?.method ?? "GET"} ${path}`;
      const body = init?.body ? JSON.parse(String(init.body)) : undefined;
      requests.push({ route, body });
      if (!answers[route]) throw new Error(`Unexpected request: ${route}`);
      return answers[route]();
    });
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("sends the level, the browser time zone, and the age answer", async () => {
    await openForm();
    expect(
      screen.getByRole("radio", { name: /Lower intermediate/ }),
    ).toHaveProperty("checked", true);
    choose(/^Intermediate/);
    choose("I am 14 or older");
    press("Continue");

    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    expect(requestsTo(ONBOARDING)[0].body).toEqual({
      level: "intermediate",
      timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
      age: "14_or_older",
    });
    // Everything else is refused until onboarding is done.
    expect(requests.map(({ route }) => route)).toEqual([ME, ONBOARDING]);
  });

  it("asks to agree only to the terms and names both documents", async () => {
    await openForm();
    const agreement = screen.getByText(/By continuing, you agree/);
    expect(agreement.textContent).toBe(
      "By continuing, you agree to our Terms of Service.",
    );
    expect(agreement.querySelector("a")?.getAttribute("href")).toBe("/terms");
    const notice = screen.getByText(/explains how we use your data/);
    expect(notice.textContent).toBe(
      "Our Privacy Notice explains how we use your data. We recently updated both documents.",
    );
    expect(notice.querySelector("a")?.getAttribute("href")).toBe("/privacy");
    expect(screen.queryByRole("checkbox")).toBeNull();
  });

  it("limits the automatic deletion to new accounts", async () => {
    await openForm();
    // The page cannot tell a new account from one that existed before.
    expect(
      screen.getByText(
        /New accounts that don’t finish this step are deleted after about a day\./,
      ),
    ).toBeTruthy();
  });

  it("asks for an age answer instead of assuming one", async () => {
    await openForm();
    for (const radio of screen.getAllByRole("radio", { name: /I am/ })) {
      expect(radio).toHaveProperty("checked", false);
    }
    press("Continue");
    expect(requestsTo(ONBOARDING)).toEqual([]);
  });

  it("prefers the account's time zone and sends the chosen one", async () => {
    answers[ME] = () =>
      Response.json({ user: { ...newUser, timeZone: "Asia/Kolkata" } });
    await openForm();
    const select = screen.getByLabelText("Your time zone");
    expect(select).toHaveProperty("value", "Asia/Kolkata");
    fireEvent.change(select, { target: { value: "Europe/Paris" } });
    choose("I am 14 or older");
    press("Continue");
    await waitFor(() => expect(requestsTo(ONBOARDING)).toHaveLength(1));
    expect(requestsTo(ONBOARDING)[0].body).toMatchObject({
      timeZone: "Europe/Paris",
    });
  });

  it.each([
    [400, /We can’t use that time zone/],
    [500, /We couldn’t confirm that your settings were saved/],
  ])("keeps the answers after a %i", async (status, message) => {
    answers[ONBOARDING] = failure(status);
    await openForm();
    choose("I am 14 or older");
    press("Continue");
    expect(await screen.findByText(message)).toBeTruthy();
    expect(
      screen.getByRole("radio", { name: "I am 14 or older" }),
    ).toHaveProperty("checked", true);
    expect(mocks.replace).not.toHaveBeenCalled();
  });

  it("deletes nothing before someone under 14 confirms, and clears a wrong answer", async () => {
    await openForm();
    choose("I am under 14");
    press("Continue");
    expect(document.activeElement).toBe(
      screen.getByRole("heading", { name: "Are you under 14?" }),
    );

    press("No, go back");
    expect(document.activeElement).toBe(
      screen.getByRole("radio", { name: "I am 14 or older" }),
    );
    expect(screen.getByRole("radio", { name: "I am under 14" })).toHaveProperty(
      "checked",
      false,
    );
    expect(requests.map(({ route }) => route)).toEqual([ME]);
  });

  it("deletes the account after the confirmation and returns home", async () => {
    await openForm();
    choose("I am under 14");
    press("Continue");
    press("Permanently delete my account");
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    expect(requestsTo(DELETION).map(({ body }) => body)).toEqual([
      { confirmation: "DELETE" },
    ]);
    expect(requestsTo(ONBOARDING)).toEqual([]);
  });

  it("cancels only after a confirmation and keeps the answers on the way back", async () => {
    await openForm();
    choose("I am 14 or older");
    press("Cancel and delete account");
    expect(document.activeElement).toBe(
      screen.getByRole("heading", { name: "Cancel and delete your account?" }),
    );
    expect(
      screen.queryByRole("button", { name: "Cancel and delete account" }),
    ).toBeNull();

    press("Keep my account");
    const cancel = screen.getByRole("button", {
      name: "Cancel and delete account",
    });
    expect(document.activeElement).toBe(cancel);
    expect(
      screen.getByRole("radio", { name: "I am 14 or older" }),
    ).toHaveProperty("checked", true);
    expect(requests.map(({ route }) => route)).toEqual([ME]);

    fireEvent.click(cancel);
    press("Permanently delete my account");
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    expect(requestsTo(DELETION).map(({ body }) => body)).toEqual([
      { confirmation: "DELETE" },
    ]);
    expect(requestsTo(LOGOUT)).toEqual([]);
  });

  it("does not call a 500 a failure when canceling", async () => {
    answers[DELETION] = failure(500);
    await openForm();
    press("Cancel and delete account");
    answers[ME] = failure(503);
    press("Permanently delete my account");
    expect(await screen.findByText(/We couldn’t confirm whether/)).toBeTruthy();
    answers[ME] = () => Response.json({ user: null });
    press("Check again");
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    expect(requestsTo(DELETION)).toHaveLength(1);
  });

  it.each([
    ["signed out", { user: null }],
    ["already set up", { user: { ...newUser, onboardingRequired: false } }],
  ])("returns home when %s", async (_name, me) => {
    answers[ME] = () => Response.json(me);
    render(<OnboardingPage />);
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    expect(screen.queryByRole("button", { name: "Continue" })).toBeNull();
  });

  it("offers a retry during maintenance", async () => {
    answers[ME] = failure(503);
    render(<OnboardingPage />);
    const retry = await screen.findByRole("button", { name: "Try again" });
    answers[ME] = () => Response.json({ user: newUser });
    fireEvent.click(retry);
    expect(
      await screen.findByRole("heading", { name: "Welcome, Learner" }),
    ).toBeTruthy();
  });

  it("allows logging out", async () => {
    await openForm();
    press("Log out");
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    expect(requestsTo(LOGOUT)).toHaveLength(1);
  });
});
