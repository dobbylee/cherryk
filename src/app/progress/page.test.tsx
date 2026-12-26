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
import accountFixtures from "@/lib/contracts/fixtures/account.json";
import fixtures from "@/lib/contracts/fixtures/learning-progress.json";
import ProgressPage from "./page";

const mocks = vi.hoisted(() => ({ replace: vi.fn() }));
vi.mock("next/navigation", () => {
  const router = { replace: mocks.replace };
  return { usePathname: () => "/progress", useRouter: () => router };
});

const ME = "GET /api/v1/auth/me";
const SKILLS = "GET /api/v1/learning/skills";
const CALENDAR = "GET /api/v1/learning/calendar";
const MISTAKES = "GET /api/v1/learning/mistakes?category=particles";
const HISTORY = "GET /api/v1/corrections";
const DETAIL = "GET /api/v1/corrections/2001";
const DELETE = "DELETE /api/v1/corrections/2001";

const [correction] = fixtures.correctionHistoryResponse.items;
const signedIn = accountFixtures.onboardingResponse;
const otherUser = { user: { ...signedIn.user, id: "99" } };

let answers: Record<string, () => Response | Promise<Response>>;
let requests: string[];

const json = (body: unknown) => () => Response.json(body);
const failure =
  (status: number, code = "server_error") =>
  () =>
    Response.json({ error: { code, message: "Failed." } }, { status });
const count = (route: string) =>
  requests.filter((request) => request === route).length;
const button = (name: string | RegExp) => screen.getByRole("button", { name });
const press = (name: string | RegExp) => fireEvent.click(button(name));

async function openProgress() {
  render(<ProgressPage />);
  await screen.findByText("Improving");
  await screen.findByRole("table");
  await screen.findByText(correction.preview);
}

async function openDetail() {
  press("View");
  await screen.findByText(fixtures.correctionDetailResponse.correctedText);
}

describe("ProgressPage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    requests = [];
    answers = {
      [ME]: json(signedIn),
      [SKILLS]: json(fixtures.learningSkillsResponse),
      [CALENDAR]: json(fixtures.learningCalendarResponse),
      [MISTAKES]: json(fixtures.learningMistakesResponse),
      [HISTORY]: json(fixtures.correctionHistoryResponse),
      [DETAIL]: json(fixtures.correctionDetailResponse),
      [DELETE]: () => new Response(null, { status: 204 }),
      "POST /api/auth/refresh": failure(401, "unauthorized"),
    };
    vi.stubGlobal("fetch", async (path: string, init?: RequestInit) => {
      const route = `${init?.method ?? "GET"} ${path}`;
      requests.push(route);
      if (!answers[route]) throw new Error(`Unexpected request: ${route}`);
      return answers[route]();
    });
  });
  afterEach(() => {
    cleanup();
    vi.unstubAllGlobals();
  });

  it("shows every area with its state in words", async () => {
    await openProgress();

    expect(
      screen.getByText("2 of 3 correct · Mistakes in 1 correction"),
    ).toBeTruthy();
    expect(screen.getAllByText("Not enough data yet")).toHaveLength(5);
    expect(screen.getByText(/isn’t counted/)).toBeTruthy();
    // Areas without a mistake have nothing to open.
    expect(screen.getAllByRole("button", { name: /mistakes in/ })).toHaveLength(
      1,
    );
  });

  it("opens the mistakes of an area page by page and tolerates missing parts", async () => {
    const cursor = fixtures.learningMistakesResponse.nextCursor;
    answers[`${MISTAKES}&cursor=${cursor}`] = json({
      items: [
        {
          ...fixtures.learningMistakesResponse.items[0],
          mistakeId: "6999",
          explanationEn: "An older explanation.",
        },
      ],
      nextCursor: null,
    });
    await openProgress();
    const toggle = button("See mistakes in Particles");
    expect(toggle.getAttribute("aria-expanded")).toBe("false");

    fireEvent.click(toggle);
    expect(await screen.findByText(/happens at school/)).toBeTruthy();
    expect(toggle.getAttribute("aria-expanded")).toBe("true");
    expect(
      screen.getByText("No details were saved for this one."),
    ).toBeTruthy();
    const more = button("Show more mistakes");
    more.focus();
    fireEvent.click(more);
    fireEvent.click(more);
    expect(document.activeElement).toBe(more);

    expect(await screen.findByText("An older explanation.")).toBeTruthy();
    expect(screen.getByText(/happens at school/)).toBeTruthy();
    expect(screen.queryByRole("button", { name: /Show more/ })).toBeNull();
    expect(count(`${MISTAKES}&cursor=${cursor}`)).toBe(1);
    fireEvent.click(toggle);
    expect(screen.queryByText(/happens at school/)).toBeNull();
  });

  it("names every day of the calendar and adds up the month and the year", async () => {
    await openProgress();
    const table = screen.getByRole("table");

    expect(within(table).getByText("Dec 26, 2026: 3 activities")).toBeTruthy();
    expect(within(table).getByText("Dec 24, 2026: 1 activity")).toBeTruthy();
    expect(within(table).getByText("Dec 25, 2026: no activity")).toBeTruthy();
    expect(within(table).getAllByRole("rowheader")).toHaveLength(7);
    for (const period of ["December 2026", "All of 2026"]) {
      expect(screen.getByText(period).nextElementSibling?.textContent).toBe(
        "2 learning days4 activities",
      );
    }
  });

  it.each([
    [SKILLS, /couldn’t load your strengths/, "Improving"],
    [CALENDAR, /couldn’t load your learning calendar/, "December 2026"],
    [HISTORY, /couldn’t load your corrections/, correction.preview],
  ])(
    "shows a failure of %s only in its section and loads it again",
    async (route, message, content) => {
      const answer = answers[route];
      answers[route] = failure(500);
      render(<ProgressPage />);

      expect((await screen.findByRole("alert")).textContent).toMatch(message);
      await waitFor(() => expect(screen.queryAllByRole("status")).toEqual([]));
      expect(screen.queryByText(content)).toBeNull();
      expect(screen.queryByText(/No corrections yet/)).toBeNull();

      answers[route] = answer;
      press("Try again");
      expect(await screen.findByText(content)).toBeTruthy();
      expect(screen.queryByRole("alert")).toBeNull();
    },
  );

  it("says so when there are no corrections", async () => {
    answers[HISTORY] = json({ items: [], nextCursor: null });
    render(<ProgressPage />);
    expect(await screen.findByText(/No corrections yet/)).toBeTruthy();
  });

  it("keeps the loaded corrections when the next page fails", async () => {
    answers[HISTORY] = json({ items: [correction], nextCursor: "next" });
    const next = `${HISTORY}?cursor=next`;
    answers[next] = failure(500);
    await openProgress();

    press("Show more corrections");
    expect(await screen.findByRole("alert")).toBeTruthy();
    expect(screen.getByText(correction.preview)).toBeTruthy();

    answers[next] = json({
      items: [{ ...correction, correctionId: "1999", preview: "더 오래된 글" }],
      nextCursor: null,
    });
    press("Try again");
    expect(await screen.findByText("더 오래된 글")).toBeTruthy();
    expect(screen.getByText(correction.preview)).toBeTruthy();
  });

  it("deletes only after a confirmation and then counts everything again", async () => {
    await openProgress();
    await openDetail();
    press("Delete correction");
    expect(document.activeElement).toBe(button("Keep it"));
    expect(screen.getByText(/may change your streak/)).toBeTruthy();
    press("Keep it");
    expect(document.activeElement).toBe(button("Delete correction"));
    expect(count(DELETE)).toBe(0);

    press("Delete correction");
    fireEvent.click(button("Yes, delete it"));
    fireEvent.click(button("Deleting..."));

    expect(await screen.findByText("The correction is deleted.")).toBeTruthy();
    expect(screen.queryByText(correction.preview)).toBeNull();
    expect(document.activeElement?.textContent).toBe("Past corrections");
    await waitFor(() => {
      expect([count(DELETE), count(SKILLS), count(CALENDAR)]).toEqual([
        1, 2, 2,
      ]);
    });
  });

  it("treats a correction that is already gone as deleted", async () => {
    answers[DELETE] = failure(404, "correction_not_found");
    await openProgress();
    await openDetail();
    press("Delete correction");
    press("Yes, delete it");
    expect(await screen.findByText("The correction is deleted.")).toBeTruthy();
  });

  it("never calls it deleted when another account is signed in now", async () => {
    await openProgress();
    await openDetail();
    answers[DELETE] = failure(404, "correction_not_found");
    answers[ME] = json(otherUser);
    answers[HISTORY] = json({ items: [], nextCursor: null });
    press("Delete correction");
    press("Yes, delete it");

    expect(
      await screen.findByText(/different account\. Nothing was deleted\./),
    ).toBeTruthy();
    expect(screen.queryByText("The correction is deleted.")).toBeNull();
    expect(screen.queryByText(correction.preview)).toBeNull();
  });

  it("keeps the correction and offers another try when deleting fails", async () => {
    answers[DELETE] = failure(500);
    await openProgress();
    await openDetail();
    press("Delete correction");
    press("Yes, delete it");

    expect(await screen.findByText(/couldn’t confirm/)).toBeTruthy();
    expect(screen.getAllByText(correction.preview)).not.toEqual([]);
    expect(button("Yes, delete it")).toBeTruthy();
    expect(count(SKILLS)).toBe(1);
  });

  it("shows old numbers no longer when they cannot be counted again", async () => {
    await openProgress();
    await openDetail();
    answers[SKILLS] = failure(500);
    press("Delete correction");
    press("Yes, delete it");

    expect(
      await screen.findByText(/couldn’t load your strengths/),
    ).toBeTruthy();
    expect(screen.queryByText("Improving")).toBeNull();
  });

  it("never adds the records of another account to the list", async () => {
    answers[HISTORY] = json({ items: [correction], nextCursor: "next" });
    await openProgress();
    answers[ME] = json(otherUser);
    answers[HISTORY] = json({ items: [], nextCursor: null });
    press("Show more corrections");

    expect(await screen.findByText(/different account/)).toBeTruthy();
    expect(count(`${HISTORY}?cursor=next`)).toBe(0);
    expect(screen.queryByText(correction.preview)).toBeNull();
  });

  it.each([
    ["See mistakes in Particles", MISTAKES],
    ["View", DETAIL],
  ])(
    "asks for nothing on %s when another account is signed in now",
    async (name, route) => {
      await openProgress();
      answers[ME] = json(otherUser);
      press(name);

      expect(await screen.findByText(/different account/)).toBeTruthy();
      expect(count(route)).toBe(0);
    },
  );

  it("removes a correction that was deleted elsewhere when it is opened", async () => {
    answers[DETAIL] = failure(404, "correction_not_found");
    await openProgress();
    press("View");

    expect(
      await screen.findByText("This correction was already deleted."),
    ).toBeTruthy();
    expect(screen.queryByText(correction.preview)).toBeNull();
    await waitFor(() => expect(count(SKILLS)).toBe(2));
  });

  it("keeps the correction when a 404 does not say that it is gone", async () => {
    answers[DETAIL] = () => new Response(null, { status: 404 });
    await openProgress();
    press("View");

    expect(
      await screen.findByText(/couldn’t load this correction/),
    ).toBeTruthy();
    expect(screen.getByText(correction.preview)).toBeTruthy();
    expect(button("Try again")).toBeTruthy();
  });

  it("keeps the correction open until its deletion has ended", async () => {
    let finish: (response: Response) => void = () => {};
    answers[DELETE] = () =>
      new Promise((resolve) => {
        finish = resolve;
      });
    await openProgress();
    await openDetail();
    press("Delete correction");
    press("Yes, delete it");
    expect((button("Close") as HTMLButtonElement).disabled).toBe(true);

    await waitFor(() => expect(count(DELETE)).toBe(1));
    finish(failure(500)());
    expect(await screen.findByText(/couldn’t confirm/)).toBeTruthy();
    expect((button("Close") as HTMLButtonElement).disabled).toBe(false);
  });

  it("loads open mistakes again after a deletion even if their number is the same", async () => {
    await openProgress();
    press("See mistakes in Particles");
    await screen.findByText(/happens at school/);
    await openDetail();
    const [particles, ...others] = fixtures.learningSkillsResponse.skills;
    answers[SKILLS] = json({
      skills: [
        { ...particles, lastEvidenceAt: "2026-12-26T09:00:00Z" },
        ...others,
      ],
    });
    answers[MISTAKES] = json({ items: [], nextCursor: null });
    press("Delete correction");
    press("Yes, delete it");

    await waitFor(() => expect(count(MISTAKES)).toBe(2));
    await waitFor(() =>
      expect(screen.queryByText(/happens at school/)).toBeNull(),
    );
  });

  it("goes home when the session has ended", async () => {
    answers[HISTORY] = failure(401, "unauthorized");
    render(<ProgressPage />);
    await waitFor(() => expect(mocks.replace).toHaveBeenCalledWith("/"));
  });
});
