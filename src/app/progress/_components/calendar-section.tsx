import { useState } from "react";
import {
  PageSection,
  SectionError,
  SectionLoading,
} from "@/app/_components/page-section";
import type { LearningCalendarResponse } from "@/lib/contracts/learning";
import {
  addMonths,
  clampMonth,
  countLabel,
  monthName,
  monthOf,
  monthWeeks,
  totalFor,
} from "../_lib/month-calendar";
import type { useSectionData } from "../_hooks/use-section-data";

const weekdays = [
  "Sunday",
  "Monday",
  "Tuesday",
  "Wednesday",
  "Thursday",
  "Friday",
  "Saturday",
];

const months = Array.from({ length: 12 }, (_, index) =>
  String(index + 1).padStart(2, "0"),
);

export function CalendarSection({
  calendar,
}: {
  calendar: ReturnType<typeof useSectionData<LearningCalendarResponse>>;
}) {
  return (
    <PageSection id="calendar-title" isCompact title="Learning calendar">
      {calendar.data ? (
        <MonthCalendar calendar={calendar.data} />
      ) : calendar.error ? (
        <SectionError
          message="We couldn’t load your learning calendar."
          onRetry={calendar.reload}
        />
      ) : (
        <SectionLoading message="Loading your learning calendar..." />
      )}
    </PageSection>
  );
}

function MonthCalendar({ calendar }: { calendar: LearningCalendarResponse }) {
  const { days, from, timeZone, today } = calendar;
  const firstMonth = monthOf(from);
  const lastMonth = monthOf(today);
  const [chosen, setChosen] = useState<string | null>(null);
  const [announcement, setAnnouncement] = useState("");
  // Deleting a correction can move the first month.
  const month = clampMonth(chosen ?? lastMonth, firstMonth, lastMonth);
  const [year, monthNumber] = month.split("-");
  const years = Array.from(
    { length: Number(lastMonth.slice(0, 4)) - Number(from.slice(0, 4)) + 1 },
    (_, index) => String(Number(lastMonth.slice(0, 4)) - index),
  );
  const counts = new Map(days.map(({ count, date }) => [date, count]));

  function choose(next: string) {
    setAnnouncement("");
    setChosen(next);
  }

  /** The focus stays on the button, so the new month is said separately. */
  function step(count: number) {
    const next = clampMonth(addMonths(month, count), firstMonth, lastMonth);
    setChosen(next);
    setAnnouncement(`${monthName(next)} ${next.slice(0, 4)}`);
  }

  return (
    <div className="grid gap-3">
      <p aria-live="polite" className="sr-only">
        {announcement}
      </p>
      <div className="flex items-center gap-1">
        <StepButton
          isDisabled={month === firstMonth}
          label="Previous month"
          onClick={() => step(-1)}
          path="m10 4-4 4 4 4"
        />
        <select
          aria-label="Month"
          className="form-control min-h-10 min-w-0 flex-1 px-1.5 text-base font-semibold"
          onChange={(event) => choose(`${year}-${event.target.value}`)}
          value={monthNumber}
        >
          {months
            .filter((number) => {
              const option = `${year}-${number}`;
              return option >= firstMonth && option <= lastMonth;
            })
            .map((number) => (
              <option key={number} value={number}>
                {monthName(`${year}-${number}`)}
              </option>
            ))}
        </select>
        <select
          aria-label="Year"
          className="form-control min-h-10 w-20! shrink-0 px-1.5 text-base font-semibold"
          onChange={(event) => choose(`${event.target.value}-${monthNumber}`)}
          value={year}
        >
          {years.map((option) => (
            <option key={option} value={option}>
              {option}
            </option>
          ))}
        </select>
        <StepButton
          isDisabled={month === lastMonth}
          label="Next month"
          onClick={() => step(1)}
          path="m6 4 4 4-4 4"
        />
      </div>

      <table className="w-full table-fixed text-center text-sm">
        <caption className="sr-only">
          Learning days in {monthName(month)} {year}
        </caption>
        <thead>
          <tr className="text-xs text-[var(--muted)]">
            {weekdays.map((name) => (
              <th className="pb-1 font-semibold" key={name} scope="col">
                <abbr className="no-underline" title={name}>
                  {name.slice(0, 2)}
                </abbr>
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {monthWeeks(month).map((week, index) => (
            <tr key={index}>
              {week.map((date, weekday) => (
                <td className="p-0.5" key={weekday}>
                  {date ? (
                    <DayCell
                      count={counts.get(date) ?? 0}
                      date={date}
                      today={today}
                    />
                  ) : null}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>

      <dl className="grid grid-cols-2 divide-x divide-[var(--line)] rounded-xl bg-[var(--accent-faint)] py-2.5">
        <Total label={monthName(month)} total={totalFor(days, month)} />
        <Total label={year} total={totalFor(days, year)} />
      </dl>
      <p className="text-xs break-words text-[var(--muted)]">
        Your time zone: {timeZone.replaceAll("_", " ")}
      </p>
    </div>
  );
}

function DayCell({
  count,
  date,
  today,
}: {
  count: number;
  date: string;
  today: string;
}) {
  const label = count ? countLabel(count, "activity", "activities") : undefined;
  const style = count
    ? "bg-[var(--accent)] font-bold text-white"
    : "text-[var(--muted)]";

  return (
    <span
      aria-current={date === today ? "date" : undefined}
      className={`mx-auto flex h-8 w-8 items-center justify-center rounded-lg ${style} ${
        date === today ? "ring-2 ring-[var(--warm)] ring-offset-1" : ""
      } ${date > today ? "opacity-50" : ""}`}
      title={label}
    >
      {Number(date.slice(-2))}
      {label ? <span className="sr-only">, {label}</span> : null}
    </span>
  );
}

function StepButton({
  isDisabled,
  label,
  onClick,
  path,
}: {
  isDisabled: boolean;
  label: string;
  onClick: () => void;
  path: string;
}) {
  // aria-disabled keeps the focus here when the last month is reached.
  return (
    <button
      aria-disabled={isDisabled}
      aria-label={label}
      className="button-quiet min-h-10! w-9 shrink-0 p-0! aria-disabled:cursor-not-allowed aria-disabled:opacity-40"
      onClick={onClick}
      type="button"
    >
      <svg
        aria-hidden="true"
        className="h-4 w-4"
        fill="none"
        viewBox="0 0 16 16"
      >
        <path
          d={path}
          stroke="currentColor"
          strokeLinecap="round"
          strokeLinejoin="round"
          strokeWidth="1.75"
        />
      </svg>
    </button>
  );
}

function Total({
  label,
  total,
}: {
  label: string;
  total: ReturnType<typeof totalFor>;
}) {
  return (
    <div className="px-3">
      <dt className="text-xs font-semibold text-[var(--foreground-soft)]">
        {label}
      </dt>
      <dd className="text-base font-bold">
        {countLabel(total.days, "day", "days")}
        <span className="block text-xs font-medium text-[var(--foreground-soft)]">
          {countLabel(total.activities, "activity", "activities")}
        </span>
      </dd>
    </div>
  );
}
