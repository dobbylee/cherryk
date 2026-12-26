import { describe, expect, it } from "vitest";
import {
  activityLevel,
  calendarWeeks,
  monthLabels,
  totalFor,
} from "./activity-calendar";

function calendar(today: string, days: { date: string; count: number }[] = []) {
  return { timeZone: "Asia/Seoul", from: "2025-01-01", today, days };
}

describe("activity calendar", () => {
  it.each(["2026-12-26", "2026-12-27", "2028-02-29", "2026-03-11"])(
    "shows 53 unbroken weeks from a Sunday to %s",
    (today) => {
      const weeks = calendarWeeks(calendar(today));
      const dates = weeks.flat().flatMap((day) => (day ? [day.date] : []));

      expect(weeks).toHaveLength(53);
      expect(new Date(dates[0]).getUTCDay()).toBe(0);
      expect(dates.at(-1)).toBe(today);
      dates.slice(1).forEach((date, index) => {
        expect(Date.parse(date) - Date.parse(dates[index])).toBe(86_400_000);
      });
      // The backend sends 371 days, which always covers what is shown.
      expect(dates.length).toBeLessThanOrEqual(371);
    },
  );

  it("puts the counts on their dates and leaves days to come empty", () => {
    const weeks = calendarWeeks(
      calendar("2026-12-23", [{ date: "2026-12-22", count: 4 }]),
    );

    expect(weeks.at(-1)).toEqual([
      { date: "2026-12-20", count: 0 },
      { date: "2026-12-21", count: 0 },
      { date: "2026-12-22", count: 4 },
      { date: "2026-12-23", count: 0 },
      null,
      null,
      null,
    ]);
  });

  it("labels each month once", () => {
    const labels = monthLabels(calendarWeeks(calendar("2026-12-26")));

    expect(labels.filter(Boolean)).toEqual(
      "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(" "),
    );
  });

  it("adds up only the requested period", () => {
    const days = [
      { date: "2025-12-31", count: 9 },
      { date: "2026-01-01", count: 1 },
      { date: "2026-12-01", count: 2 },
      { date: "2026-12-26", count: 3 },
    ];

    expect(totalFor(days, "2026-12")).toEqual({ days: 2, activities: 5 });
    expect(totalFor(days, "2026-")).toEqual({ days: 3, activities: 6 });
  });

  it("has four levels", () => {
    expect([0, 1, 4, 5, 9, 10, 99].map(activityLevel)).toEqual([
      0, 1, 1, 2, 2, 3, 3,
    ]);
  });
});
