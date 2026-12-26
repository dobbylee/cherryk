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
const { user } = fixtures.onboardingResponse;
const otherUser = { ...user, id: "2", displayName: "Other" };
const [currentDevice, otherDevice] = fixtures.accountSessionsResponse.sessions;
const ME = "GET /api/v1/auth/me";
const ACCOUNT = "GET /api/v1/account";
const UPDATE = "PATCH /api/v1/account";
const SESSIONS = "GET /api/v1/account/sessions";
const REMOTE_SIGN_OUT = `DELETE /api/v1/account/sessions/${otherDevice.id}`;
const EXPORT = "POST /api/v1/account/export";
const DELETION = "POST /api/v1/account/deletion";

let answers: Record<string, () => Response | Promise<Response>>;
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
    expect(requestsTo(UPDATE)[0].body).toEqual({
      userId: "1",
      timeZone: "Asia/Tokyo",
    });
    expect(
      screen.getByText(/Past learning days stay as they are/),
    ).toBeTruthy();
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

    answers[EXPORT] = failure(429, "rate_limited");
    press("Download my data");
    expect(
      await screen.findByText(/several times in the last hour/),
    ).toBeTruthy();

    answers[EXPORT] = failure(500);
    press("Download my data");
    expect(
      await screen.findByText(/We couldn’t prepare your file/),
    ).toBeTruthy();
    expect(saved).toHaveLength(1);
  });

  it("does not delete the account while its data is being downloaded", async () => {
    Object.assign(URL, {
      createObjectURL: vi.fn(() => "blob:1"),
      revokeObjectURL: vi.fn(),
    });
    vi.spyOn(HTMLAnchorElement.prototype, "click").mockReturnValue();
    let finish: (response: Response) => void = () => {};
    answers[EXPORT] = () => new Promise((resolve) => (finish = resolve));
    const deleteButton = () =>
      screen.getByRole("button", { name: "Permanently delete my account" });
    await openSettings();
    press("Download my data");
    press("Delete my account");
    const input = screen.getByLabelText("Type DELETE to confirm");
    fireEvent.change(input, { target: { value: "DELETE" } });
    expect(deleteButton()).toHaveProperty("disabled", true);
    fireEvent.submit(input);
    expect(requestsTo(DELETION)).toEqual([]);

    finish(new Response('{"schemaVersion":1}'));
    await waitFor(() =>
      expect(deleteButton()).toHaveProperty("disabled", false),
    );
  });

  it.each(["", '{"schemaVersion":1,"corrections":[{"id":"1"}'])(
    "does not save an incomplete file: %j",
    async (truncated) => {
      const createObjectURL = vi.fn(() => "blob:1");
      Object.assign(URL, { createObjectURL, revokeObjectURL: vi.fn() });
      await openSettings();
      answers[EXPORT] = () => new Response(truncated);
      press("Download my data");
      expect(
        await screen.findByText(/We couldn’t prepare your file/),
      ).toBeTruthy();
      expect(createObjectURL).not.toHaveBeenCalled();
    },
  );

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
      { confirmation: "DELETE", userId: user.id },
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

  it("asks to check again before another try when the account is still there", async () => {
    answers[DELETION] = failure(500);
    await openSettings();
    confirmDeletion();
    const check = await screen.findByRole("button", { name: "Check again" });
    expect(screen.getByText(/doesn’t appear to be deleted yet/)).toBeTruthy();
    expect(screen.queryByText(/hasn’t been deleted/)).toBeNull();
    await waitFor(() => expect(document.activeElement).toBe(check));
    expect(
      screen.queryByRole("button", { name: "Permanently delete my account" }),
    ).toBeNull();

    fireEvent.click(check);
    const message = await screen.findByText(/still appears to be there/);
    await waitFor(() => expect(document.activeElement).toBe(message));
    expect(requestsTo(DELETION)).toHaveLength(1);

    // The first request did delete the account, only later.
    answers[DELETION] = failure(401, "unauthorized");
    press("Permanently delete my account");
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    cleanup();
    answers[ME] = () => Response.json({ user: null });
    render(<HomePage />);
    expect(
      await screen.findByText(/appears to have been deleted/),
    ).toBeTruthy();
  });

  it("does not take a revoked session for a deletion", async () => {
    answers[DELETION] = failure(500);
    await openSettings();
    confirmDeletion();
    const check = await screen.findByRole("button", { name: "Check again" });
    answers[ME] = failure(401, "unauthorized");
    answers["POST /api/auth/refresh"] = failure(401, "session_revoked");
    fireEvent.click(check);
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    cleanup();
    answers[ME] = () => Response.json({ user: null });
    render(<HomePage />);
    expect(
      await screen.findByText(/signing in again creates a new account/),
    ).toBeTruthy();
    expect(screen.queryByText(/appears to have been deleted/)).toBeNull();
  });

  it("shows the current account when another tab changed it before the deletion", async () => {
    await openSettings();
    press("Delete my account");
    expect(screen.getByText(/Account to delete/).textContent).toBe(
      `Account to delete: ${account.email}`,
    );
    press("Keep my account");

    answers[ME] = () => Response.json({ user: otherUser });
    answers[ACCOUNT] = () =>
      Response.json({ ...account, email: "other@example.com" });
    answers[DELETION] = failure(409, "account_changed");
    confirmDeletion();
    const notice = await screen.findByText(
      /different account\. Nothing was deleted\./,
    );
    await waitFor(() => expect(document.activeElement).toBe(notice));
    expect(await screen.findByText("other@example.com")).toBeTruthy();
    expect(screen.queryByLabelText("Type DELETE to confirm")).toBeNull();
    expect(requestsTo(DELETION).map(({ body }) => body)).toEqual([
      { confirmation: "DELETE", userId: user.id },
    ]);
  });

  it("keeps the previous account's result open when another one is signed in", async () => {
    answers[DELETION] = failure(500);
    await openSettings();
    answers[ME] = () => Response.json({ user: otherUser });
    confirmDeletion();
    expect(
      await screen.findByText(/whether the previous account was deleted/),
    ).toBeTruthy();
  });

  it("does not report another account's 404 as a signed-out device", async () => {
    await openSettings();
    answers[REMOTE_SIGN_OUT] = failure(404, "session_not_found");
    answers[ME] = () => Response.json({ user: otherUser });
    answers[SESSIONS] = () => Response.json({ sessions: [currentDevice] });
    press(`Sign out ${otherDevice.deviceName}`);
    expect(
      await screen.findByText(
        /different account\. No other device was signed out\./,
      ),
    ).toBeTruthy();
    expect(screen.queryByText(/is signed out\./)).toBeNull();
    expect(
      await screen.findByText("No other devices are signed in."),
    ).toBeTruthy();
  });

  it("does not report a device as signed out when the account is unknown", async () => {
    await openSettings();
    answers[REMOTE_SIGN_OUT] = failure(404, "session_not_found");
    answers[ME] = failure(503);
    press(`Sign out ${otherDevice.deviceName}`);
    expect(await screen.findByText(/We couldn’t confirm that/)).toBeTruthy();
    expect(screen.getByText(otherDevice.deviceName)).toBeTruthy();

    answers[ME] = () => Response.json({ user: null });
    press(`Sign out ${otherDevice.deviceName}`);
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
    expect(screen.queryByText(/is signed out\./)).toBeNull();
  });

  it("does not save another account's data as a file", async () => {
    const createObjectURL = vi.fn(() => "blob:1");
    Object.assign(URL, { createObjectURL, revokeObjectURL: vi.fn() });
    await openSettings();
    answers[ME] = () => Response.json({ user: otherUser });
    press("Download my data");
    expect(
      await screen.findByText(/different account\. Nothing was downloaded\./),
    ).toBeTruthy();
    expect(createObjectURL).not.toHaveBeenCalled();
  });

  it("keeps the rest of the page when a retry cannot confirm the account", async () => {
    answers[SESSIONS] = failure(500);
    answers[DELETION] = failure(500);
    render(<SettingsPage />);
    await screen.findByText(account.email);
    await screen.findByText("We couldn’t load your devices.");
    fireEvent.click(screen.getByRole("radio", { name: /^Intermediate/ }));
    confirmDeletion();
    await screen.findByRole("button", { name: "Check again" });

    const loads = requestsTo(SESSIONS).length;
    answers[ME] = failure(503);
    answers[SESSIONS] = () => Response.json({ sessions: [currentDevice] });
    press("Try again");
    await waitFor(() =>
      expect(screen.queryByText("We couldn’t load your devices.")).toBeNull(),
    );
    expect(
      await screen.findByText("We couldn’t load your devices."),
    ).toBeTruthy();
    expect(requestsTo(SESSIONS)).toHaveLength(loads);
    expect(screen.getByRole("button", { name: "Check again" })).toBeTruthy();
    expect(screen.getByRole("radio", { name: /^Intermediate/ })).toHaveProperty(
      "checked",
      true,
    );

    answers[ME] = () => Response.json(fixtures.onboardingResponse);
    press("Try again");
    expect(
      await screen.findByText("No other devices are signed in."),
    ).toBeTruthy();
    expect(screen.getByRole("button", { name: "Check again" })).toBeTruthy();
  });

  it("shows the current account after retrying a failed load", async () => {
    answers[ACCOUNT] = failure(500);
    render(<SettingsPage />);
    await screen.findByText("We couldn’t load your profile.");
    answers[ACCOUNT] = () => Response.json(account);
    answers[ME] = () => Response.json({ user: otherUser });
    press("Try again");
    expect(
      await screen.findByRole("button", { name: "Other account menu" }),
    ).toBeTruthy();
  });

  it("shows the current account when another tab signs in while saving", async () => {
    await openSettings();
    fireEvent.click(screen.getByRole("radio", { name: /^Intermediate/ }));
    answers[UPDATE] = () => {
      answers[ME] = () => Response.json({ user: otherUser });
      return failure(409, "account_changed")();
    };
    press("Save changes");
    expect(
      await screen.findByText(/different account\. Nothing was saved\./),
    ).toBeTruthy();
    expect(
      screen.getByRole("button", { name: "Other account menu" }),
    ).toBeTruthy();
    expect(screen.queryByText("Your settings are saved.")).toBeNull();
  });

  it("does not save settings to another account", async () => {
    await openSettings();
    fireEvent.click(screen.getByRole("radio", { name: /^Intermediate/ }));
    answers[ME] = () => Response.json({ user: otherUser });
    press("Save changes");
    expect(
      await screen.findByText(/different account\. Nothing was saved\./),
    ).toBeTruthy();
    expect(requestsTo(UPDATE)).toEqual([]);
  });

  it("blocks logging out until the deletion result is known", async () => {
    let finish!: (response: Response) => void;
    answers[DELETION] = () =>
      new Promise<Response>((resolve) => (finish = resolve));
    await openSettings();
    const menu = () => screen.getByRole("button", { name: /account menu/ });
    confirmDeletion();
    expect(menu()).toHaveProperty("disabled", true);
    await waitFor(() => expect(requestsTo(DELETION)).toHaveLength(1));
    finish(failure(500)());
    await screen.findByRole("button", { name: "Check again" });
    expect(menu()).toHaveProperty("disabled", true);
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
