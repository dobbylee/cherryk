import { describe, expect, it } from "vitest";
import {
  addMonths,
  clampMonth,
  monthName,
  monthWeeks,
  totalFor,
} from "./month-calendar";

describe("month calendar", () => {
  it.each([
    ["2026-12", 31, 5],
    ["2026-02", 28, 4],
    ["2028-02", 29, 5],
    ["2026-08", 31, 6],
  ])("has every day of %s below its weekday", (month, length, rows) => {
    const weeks = monthWeeks(month);
    const dates = weeks.flat().filter((date) => date !== null);

    expect(weeks).toHaveLength(rows);
    expect(weeks.every((week) => week.length === 7)).toBe(true);
    expect(dates).toHaveLength(length);
    expect(dates[0]).toBe(`${month}-01`);
    weeks.forEach((week) =>
      week.forEach((date, weekday) => {
        if (date) expect(new Date(date).getUTCDay()).toBe(weekday);
      }),
    );
  });

  it("moves across years and stays within the calendar", () => {
    expect(addMonths("2026-12", 1)).toBe("2027-01");
    expect(addMonths("2026-01", -1)).toBe("2025-12");
    expect(clampMonth("2025-03", "2025-11", "2026-12")).toBe("2025-11");
    expect(clampMonth("2027-01", "2025-11", "2026-12")).toBe("2026-12");
    expect(clampMonth("2026-03", "2025-11", "2026-12")).toBe("2026-03");
    expect(monthName("2026-01")).toBe("January");
  });

  it("adds up only the requested period", () => {
    const days = [
      { date: "2025-12-31", count: 9 },
      { date: "2026-01-01", count: 1 },
      { date: "2026-12-01", count: 2 },
      { date: "2026-12-26", count: 3 },
    ];

    expect(totalFor(days, "2026-12")).toEqual({ days: 2, activities: 5 });
    expect(totalFor(days, "2026")).toEqual({ days: 3, activities: 6 });
  });
});
