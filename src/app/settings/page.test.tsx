// @vitest-environment jsdom

import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import HomePage from "@/app/page";
import fixtures from "@/lib/contracts/fixtures/account.json";
import SettingsPage from "./page";

const mocks = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock("next/navigation", () => {
  const router = { replace: mocks.replace };
  return { usePathname: () => "/settings", useRouter: () => router };
});

const account = fixtures.accountResponse;
const [currentDevice, otherDevice] = fixtures.accountSessionsResponse.sessions;
const ME = "GET /api/v1/auth/me";
const ACCOUNT = "GET /api/v1/account";
const UPDATE = "PATCH /api/v1/account";
const SESSIONS = "GET /api/v1/account/sessions";
const REMOTE_SIGN_OUT = `DELETE /api/v1/account/sessions/${otherDevice.id}`;
const EXPORT = "POST /api/v1/account/export";
const DELETION = "POST /api/v1/account/deletion";

let answers: Record<string, () => Response>;
let requests: { route: string; body: unknown }[];

const noContent = () => new Response(null, { status: 204 });
const failure =
  (status: number, code = "server_error") =>
  () =>
    Response.json({ error: { code, message: "Failed." } }, { status });
const requestsTo = (route: string) =>
  requests.filter((request) => request.route === route);

async function openSettings() {
  render(<SettingsPage />);
  await screen.findByText(account.email);
  await screen.findByText(otherDevice.deviceName);
}
function press(name: string) {
  fireEvent.click(screen.getByRole("button", { name }));
}
function confirmDeletion() {
  press("Delete my account");
  fireEvent.change(screen.getByLabelText("Type DELETE to confirm"), {
    target: { value: "DELETE" },
  });
  press("Permanently delete my account");
}

describe("SettingsPage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    requests = [];
    answers = {
      [ME]: () => Response.json(fixtures.onboardingResponse),
      [ACCOUNT]: () => Response.json(account),
      [UPDATE]: () => Response.json(account),
      [SESSIONS]: () => Response.json(fixtures.accountSessionsResponse),
      [REMOTE_SIGN_OUT]: noContent,
      [EXPORT]: () => new Response('{"schemaVersion":1}'),
      [DELETION]: noContent,
      "POST /api/auth/refresh": failure(401, "unauthorized"),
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
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  it("saves only what changed and shows the time zone from the answer", async () => {
    await openSettings();
    press("Save changes");
    expect(
      await screen.findByText("There are no changes to save."),
    ).toBeTruthy();
    expect(requestsTo(UPDATE)).toEqual([]);

    answers[UPDATE] = () =>
      Response.json({ ...account, timeZone: "Asia/Kolkata" });
    const select = screen.getByLabelText<HTMLSelectElement>("Your time zone");
    expect(select.value).toBe(account.timeZone);
    fireEvent.change(select, { target: { value: "Asia/Tokyo" } });
    press("Save changes");
    expect(await screen.findByText("Your settings are saved.")).toBeTruthy();
    expect(requestsTo(UPDATE)[0].body).toEqual({ timeZone: "Asia/Tokyo" });
    expect(select.value).toBe("Asia/Kolkata");
  });

  it("keeps the choice when saving fails", async () => {
    answers[UPDATE] = failure(500);
    await openSettings();
    fireEvent.click(screen.getByRole("radio", { name: /^Intermediate/ }));
    press("Save changes");
    expect(
      await screen.findByText(/couldn’t confirm that your settings were saved/),
    ).toBeTruthy();
    expect(screen.getByRole("radio", { name: /^Intermediate/ })).toHaveProperty(
      "checked",
      true,
    );
  });

  it("loads the profile and the devices separately, each with a retry", async () => {
    answers[ACCOUNT] = failure(500);
    answers[SESSIONS] = failure(500);
    render(<SettingsPage />);
    const profile = (await screen.findByText("We couldn’t load your profile."))
      .parentElement!;
    const devices = (await screen.findByText("We couldn’t load your devices."))
      .parentElement!;

    answers[SESSIONS] = () => Response.json({ sessions: [currentDevice] });
    fireEvent.click(within(devices).getByRole("button"));
    expect(
      await screen.findByText("No other devices are signed in."),
    ).toBeTruthy();
    expect(profile.isConnected).toBe(true);

    answers[ACCOUNT] = () => Response.json(account);
    fireEvent.click(within(profile).getByRole("button"));
    expect(await screen.findByText(account.email)).toBeTruthy();
  });

  it.each([
    ["the server signs it out", noContent],
    ["it was already signed out", failure(404, "session_not_found")],
  ])("removes another device when %s", async (_name, answer) => {
    answers[REMOTE_SIGN_OUT] = answer;
    await openSettings();
    // The current device logs out from the account menu instead.
    expect(
      screen.queryByRole("button", {
        name: `Sign out ${currentDevice.deviceName}`,
      }),
    ).toBeNull();
    press(`Sign out ${otherDevice.deviceName}`);
    expect(
      await screen.findByText(`${otherDevice.deviceName} is signed out.`),
    ).toBeTruthy();
    expect(screen.queryByText(otherDevice.deviceName)).toBeNull();
    await waitFor(() =>
      expect(document.activeElement?.textContent).toBe("Signed-in devices"),
    );
  });

  it("keeps a device that could not be signed out", async () => {
    answers[REMOTE_SIGN_OUT] = failure(500);
    await openSettings();
    press(`Sign out ${otherDevice.deviceName}`);
    expect(await screen.findByText(/We couldn’t confirm that/)).toBeTruthy();
    expect(screen.getByText(otherDevice.deviceName)).toBeTruthy();
  });

  it("leaves for the home page when this device was signed out remotely", async () => {
    await openSettings();
    answers[REMOTE_SIGN_OUT] = failure(401, "unauthorized");
    press(`Sign out ${otherDevice.deviceName}`);
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
  });

  it("saves the export as a file and reports a failure", async () => {
    const createObjectURL = vi.fn((file: Blob) => `blob:${file.size}`);
    Object.assign(URL, { createObjectURL, revokeObjectURL: vi.fn() });
    const saved: string[] = [];
    vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(function (
      this: HTMLAnchorElement,
    ) {
      saved.push(this.download);
    });
    await openSettings();
    press("Download my data");
    expect(await screen.findByText(/is ready in your downloads/)).toBeTruthy();
    expect(saved).toEqual(["cherryk-data.json"]);
    expect(createObjectURL.mock.calls[0][0].size).toBe(19);

    answers[EXPORT] = failure(500);
    press("Download my data");
    expect(
      await screen.findByText(/We couldn’t prepare your file/),
    ).toBeTruthy();
    expect(saved).toHaveLength(1);
  });

  it("deletes only after the word is typed, then says so on the home page", async () => {
    await openSettings();
    press("Delete my account");
    const input = screen.getByLabelText("Type DELETE to confirm");
    expect(document.activeElement).toBe(input);
    fireEvent.change(input, { target: { value: "delete" } });
    fireEvent.submit(input);
    expect(
      screen.getByRole("button", { name: "Permanently delete my account" }),
    ).toHaveProperty("disabled", true);

    press("Keep my account");
    expect(document.activeElement?.textContent).toBe("Delete my account");
    expect(requestsTo(DELETION)).toEqual([]);

    confirmDeletion();
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    expect(requestsTo(DELETION).map(({ body }) => body)).toEqual([
      { confirmation: "DELETE" },
    ]);

    cleanup();
    answers[ME] = () => Response.json({ user: null });
    render(<HomePage />);
    expect(
      await screen.findByText(
        "Your account and all of your records have been deleted.",
      ),
    ).toHaveProperty("className", "status-success");
  });

  it("does not call a 500 a failure before checking the sign-in", async () => {
    answers[DELETION] = failure(500);
    await openSettings();
    answers[ME] = failure(503);
    confirmDeletion();
    expect(await screen.findByText(/We couldn’t confirm whether/)).toBeTruthy();
    expect(
      screen.queryByRole("button", { name: "Permanently delete my account" }),
    ).toBeNull();

    answers[ME] = failure(401, "unauthorized");
    press("Check again");
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    expect(requestsTo(DELETION)).toHaveLength(1);
  });

  it("allows another try when a 500 left the account in place", async () => {
    answers[DELETION] = failure(500);
    await openSettings();
    confirmDeletion();
    expect(
      await screen.findByText(/Your account hasn’t been deleted/),
    ).toBeTruthy();
    answers[DELETION] = noContent;
    press("Permanently delete my account");
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
  });

  it("shows the retry page during maintenance without further requests", async () => {
    answers[ME] = failure(503, "maintenance");
    render(<SettingsPage />);
    expect(
      await screen.findByRole("button", { name: "Try again" }),
    ).toBeTruthy();
    expect(requests.map(({ route }) => route)).toEqual([ME]);
  });
});
