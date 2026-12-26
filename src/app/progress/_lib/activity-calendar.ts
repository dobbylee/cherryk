import type { LearningCalendarResponse } from "@/lib/contracts/learning";

const DAY_MS = 86_400_000;
const WEEKS = 53;

export type CalendarDay = { date: string; count: number };

export type ActivityTotal = { days: number; activities: number };

/** Weeks from Sunday to Saturday, the current one last. Days to come are null. */
export function calendarWeeks({
  days,
  today,
}: LearningCalendarResponse): (CalendarDay | null)[][] {
  const counts = new Map(days.map(({ count, date }) => [date, count]));
  // Dates are handled as UTC midnights, which have no daylight saving changes.
  const lastDay = Date.parse(today);
  const firstDay =
    lastDay - (new Date(lastDay).getUTCDay() + (WEEKS - 1) * 7) * DAY_MS;

  return Array.from({ length: WEEKS }, (_, week) =>
    Array.from({ length: 7 }, (_, weekday) => {
      const day = firstDay + (week * 7 + weekday) * DAY_MS;
      if (day > lastDay) {
        return null;
      }
      const date = new Date(day).toISOString().slice(0, 10);
      return { date, count: counts.get(date) ?? 0 };
    }),
  );
}

/** Name of the month over the week in which it begins. */
export function monthLabels(weeks: (CalendarDay | null)[][]): string[] {
  return weeks.map((week) => {
    const first = week.find((day) => day?.date.endsWith("-01"));
    return first ? formatCalendarDate(first.date, { month: "short" }) : "";
  });
}

/** Totals of the days whose date starts with a year or a month, such as "2026-12". */
export function totalFor(days: CalendarDay[], period: string): ActivityTotal {
  const matching = days.filter(({ date }) => date.startsWith(period));
  return {
    days: matching.length,
    activities: matching.reduce((sum, { count }) => sum + count, 0),
  };
}

/** 0 to 3. Practice has five questions, so one set reaches the second step. */
export function activityLevel(count: number): 0 | 1 | 2 | 3 {
  if (count === 0) return 0;
  if (count < 5) return 1;
  return count < 10 ? 2 : 3;
}

export function formatCalendarDate(
  date: string,
  options: Intl.DateTimeFormatOptions,
) {
  return new Date(date).toLocaleDateString("en-US", {
    ...options,
    timeZone: "UTC",
  });
}

export function countLabel(count: number, singular: string, plural: string) {
  return `${count.toLocaleString("en-US")} ${count === 1 ? singular : plural}`;
}
