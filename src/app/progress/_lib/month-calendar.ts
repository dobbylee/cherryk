const DAY_MS = 86_400_000;

export type ActiveDay = { date: string; count: number };

/** Months and days are ISO strings, such as "2026-12", so they compare as text. */
export function monthOf(date: string) {
  return date.slice(0, 7);
}

/** Weeks from Sunday to Saturday. Places outside of the month are null. */
export function monthWeeks(month: string): (string | null)[][] {
  // UTC midnights have no daylight saving changes.
  const first = Date.parse(`${month}-01`);
  const offset = new Date(first).getUTCDay();
  const weeks: (string | null)[][] = [];
  for (let place = 0; ; place += 1) {
    const date = new Date(first + (place - offset) * DAY_MS)
      .toISOString()
      .slice(0, 10);
    const isInMonth = monthOf(date) === month;
    if (place % 7 === 0) {
      if (place > 0 && !isInMonth) {
        return weeks;
      }
      weeks.push([]);
    }
    weeks[weeks.length - 1].push(isInMonth ? date : null);
  }
}

export function addMonths(month: string, count: number) {
  const [year, number] = month.split("-").map(Number);
  return new Date(Date.UTC(year, number - 1 + count, 1))
    .toISOString()
    .slice(0, 7);
}

/** The same month of another year, or the nearest one with a calendar. */
export function clampMonth(month: string, first: string, last: string) {
  if (month < first) return first;
  return month > last ? last : month;
}

/** Totals of the days whose date starts with a year or a month. */
export function totalFor(days: ActiveDay[], period: string) {
  const matching = days.filter(({ date }) => date.startsWith(`${period}-`));
  return {
    days: matching.length,
    activities: matching.reduce((sum, { count }) => sum + count, 0),
  };
}

export function monthName(month: string) {
  return new Date(`${month}-01`).toLocaleDateString("en-US", {
    month: "long",
    timeZone: "UTC",
  });
}

export function countLabel(count: number, singular: string, plural: string) {
  return `${count.toLocaleString("en-US")} ${count === 1 ? singular : plural}`;
}
