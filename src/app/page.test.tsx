// @vitest-environment jsdom

import {
  act,
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import HomePage from "./page";
import fixtures from "@/lib/contracts/fixtures/api-v1.json";

const mocks = vi.hoisted(() => ({
  useAuthSession: vi.fn(),
  fetchLearningRhythm: vi.fn(),
}));
vi.mock("@/app/_hooks/use-auth-session", () => ({
  useAuthSession: mocks.useAuthSession,
}));
vi.mock("@/lib/api/learning", () => ({
  fetchLearningRhythm: mocks.fetchLearningRhythm,
}));
vi.mock("next/navigation", () => ({ usePathname: () => "/" }));
const rhythm = fixtures.learningRhythmResponse;
const user = {
  id: "42",
  displayName: "Learner",
  level: "beginner",
  timeZone: null as string | null,
};
function session(currentUser: typeof user | null = user) {
  mocks.useAuthSession.mockReturnValue({
    user: currentUser,
    status: currentUser ? "authenticated" : "anonymous",
    signIn: vi.fn(),
    signOut: vi.fn(),
    message: null,
  });
}
/** Only the question for the device's own zone gets [timeZone] as the answer. */
function stubDeviceZone(timeZone: string) {
  const Original = Intl.DateTimeFormat;
  vi.spyOn(Intl, "DateTimeFormat").mockImplementation(function (
    ...args: ConstructorParameters<typeof Intl.DateTimeFormat>
  ) {
    return args.length
      ? new Original(...args)
      : ({ resolvedOptions: () => ({ timeZone }) } as Intl.DateTimeFormat);
  });
}
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

describe("home learning rhythm", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    session();
    mocks.fetchLearningRhythm.mockResolvedValue(rhythm);
  });
  afterEach(() => {
    cleanup();
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  it("does not request private activity for guests", () => {
    session(null);
    render(<HomePage />);
    expect(mocks.fetchLearningRhythm).not.toHaveBeenCalled();
    expect(screen.queryByText("Your learning rhythm")).toBeNull();
  });

  it("sends no learning request while onboarding is required", () => {
    mocks.useAuthSession.mockReturnValue({
      user: null,
      status: "onboarding-required",
      signIn: vi.fn(),
      signOut: vi.fn(),
      message: null,
    });
    render(<HomePage />);
    expect(mocks.fetchLearningRhythm).not.toHaveBeenCalled();
    expect(
      screen.getByRole("button", { name: "Sign in with Google" }),
    ).toHaveProperty("disabled", true);
  });

  it.each([
    ["signed-out", true],
    ["unavailable", false],
  ])("shows guests a %s message: %s", (status, visible) => {
    mocks.useAuthSession.mockReturnValue({
      user: null,
      status,
      signIn: vi.fn(),
      signOut: vi.fn(),
      message: "Reason for the state.",
    });
    render(<HomePage />);
    expect(screen.queryByText("Reason for the state.") !== null).toBe(visible);
  });

  it("shows loading then seven actual local days and the streak", async () => {
    const pending = deferred<typeof rhythm>();
    mocks.fetchLearningRhythm.mockReturnValue(pending.promise);
    render(<HomePage />);
    expect(screen.getByRole("status").textContent).toContain("Loading");
    await act(async () => pending.resolve(rhythm));
    expect(screen.getByText("Today complete")).toBeTruthy();
    expect(screen.getByText("days in a row").parentElement?.textContent).toBe(
      "2 days in a row",
    );
    expect(
      screen.getByRole("list", { name: /last seven days/ }).children,
    ).toHaveLength(7);
    expect(
      screen.getByLabelText("2026-09-29: Learning complete, today"),
    ).toBeTruthy();
  });

  it("offers retry after an error without displaying invented zero activity", async () => {
    mocks.fetchLearningRhythm.mockRejectedValueOnce(new Error("offline"));
    render(<HomePage />);
    expect(await screen.findByRole("alert")).toBeTruthy();
    expect(screen.queryByText("days in a row")).toBeNull();
    fireEvent.click(screen.getByRole("button", { name: "Try again" }));
    expect(await screen.findByText("Today complete")).toBeTruthy();
  });

  it("shows an honest empty state", async () => {
    mocks.fetchLearningRhythm.mockResolvedValue({
      ...rhythm,
      currentStreak: 0,
      days: rhythm.days.map((day) => ({ ...day, active: false })),
    });
    render(<HomePage />);
    expect(
      await screen.findByText(
        "Start a streak with one correction or quiz answer.",
      ),
    ).toBeTruthy();
    expect(screen.getByText("days in a row").parentElement?.textContent).toBe(
      "0 days in a row",
    );
  });

  it("aborts and ignores old responses after logout or an account change", async () => {
    const pending = deferred<typeof rhythm>();
    mocks.fetchLearningRhythm.mockReturnValueOnce(pending.promise);
    const view = render(<HomePage />);
    const signal = mocks.fetchLearningRhythm.mock.calls[0][1] as AbortSignal;
    session(null);
    view.rerender(<HomePage />);
    expect(signal.aborted).toBe(true);
    session({ ...user, id: "43" });
    mocks.fetchLearningRhythm.mockResolvedValue({
      ...rhythm,
      currentStreak: 7,
    });
    view.rerender(<HomePage />);
    await screen.findByText("Today complete");
    await act(async () => pending.resolve(rhythm));
    expect(screen.getByText("days in a row").parentElement?.textContent).toBe(
      "7 days in a row",
    );
  });

  it("refreshes on returning and at midnight in the account's time zone", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    // Two minutes before midnight in New York, and in the middle of the day in Korea.
    vi.setSystemTime(new Date("2026-09-29T03:58:00Z"));
    session({ ...user, timeZone: "America/New_York" });
    mocks.fetchLearningRhythm.mockResolvedValue({
      ...rhythm,
      timeZone: "America/New_York",
    });
    render(<HomePage />);
    await screen.findByText("Today complete");
    expect(mocks.fetchLearningRhythm.mock.calls[0][0]).toBe("America/New_York");

    await act(async () => {
      window.dispatchEvent(new Event("focus"));
    });
    await waitFor(() =>
      expect(mocks.fetchLearningRhythm).toHaveBeenCalledTimes(2),
    );
    await screen.findByText("Today complete");
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000);
    });
    expect(mocks.fetchLearningRhythm).toHaveBeenCalledTimes(2);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(120_000);
    });
    expect(mocks.fetchLearningRhythm).toHaveBeenCalledTimes(3);
  });

  it("asks again when the answer arrives after midnight", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    vi.setSystemTime(new Date("2026-09-29T03:59:50Z"));
    session({ ...user, timeZone: "America/New_York" });
    const answer = { ...rhythm, timeZone: "America/New_York" };
    const late = deferred<typeof rhythm>();
    mocks.fetchLearningRhythm.mockResolvedValue(answer);
    mocks.fetchLearningRhythm.mockReturnValueOnce(late.promise);
    render(<HomePage />);
    vi.setSystemTime(new Date("2026-09-29T04:00:05Z"));
    await act(async () => late.resolve(answer));
    expect(mocks.fetchLearningRhythm).toHaveBeenCalledTimes(1);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000);
    });
    expect(mocks.fetchLearningRhythm).toHaveBeenCalledTimes(2);
  });

  it("follows the time zone of the answer when it was changed elsewhere", async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    // Two minutes before midnight in Kathmandu only.
    vi.setSystemTime(new Date("2026-09-29T18:13:00Z"));
    session({ ...user, timeZone: "America/New_York" });
    mocks.fetchLearningRhythm.mockResolvedValue({
      ...rhythm,
      timeZone: "Asia/Kathmandu",
    });
    render(<HomePage />);
    expect(await screen.findByText(/Asia\/Kathmandu/)).toBeTruthy();
    await act(async () => {
      await vi.advanceTimersByTimeAsync(60_000);
    });
    expect(mocks.fetchLearningRhythm).toHaveBeenCalledTimes(1);
    await act(async () => {
      await vi.advanceTimersByTimeAsync(120_000);
    });
    expect(mocks.fetchLearningRhythm).toHaveBeenCalledTimes(2);
  });

  it("asks for the time zone of the device while the account has none", async () => {
    stubDeviceZone("Europe/Paris");
    render(<HomePage />);
    await screen.findByText("Today complete");
    expect(mocks.fetchLearningRhythm.mock.calls[0][0]).toBe("Europe/Paris");
  });

  it.each([
    ["America/New_York", true],
    ["Asia/Seoul", false],
    // Another name for the same local time is no reason to change anything.
    ["Asia/Tokyo", false],
    ["Etc/Unknown", false],
  ])("with the device in %s mentions another time: %s", async (zone, shown) => {
    stubDeviceZone(zone);
    session({ ...user, timeZone: "Asia/Seoul" });
    render(<HomePage />);
    const change = await screen.findByRole("link", {
      name: "Change your time zone",
    });
    expect(change.getAttribute("href")).toBe("/settings");
    expect(screen.queryByText(/device is on a different time/) !== null).toBe(
      shown,
    );
  });
});
