import { useEffect, useRef } from "react";
import {
  PageSection,
  SectionError,
  SectionLoading,
} from "@/app/_components/page-section";
import type { LearningCalendarResponse } from "@/lib/contracts/learning";
import {
  activityLevel,
  calendarWeeks,
  countLabel,
  formatCalendarDate,
  monthLabels,
  totalFor,
  type ActivityTotal,
} from "../_lib/activity-calendar";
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

const levelStyles = [
  "border border-[var(--line)] bg-[var(--panel-soft)]",
  "bg-[#4f9fb0]",
  "bg-[var(--accent-strong)]",
  "bg-[#062f3a]",
];

const legend = ["No activity", "1–4", "5–9", "10 or more"];

export function CalendarSection({
  calendar,
}: {
  calendar: ReturnType<typeof useSectionData<LearningCalendarResponse>>;
}) {
  return (
    <PageSection
      description="Every saved correction and quiz answer counts as one activity on the day you made it."
      id="calendar-title"
      title="Learning calendar"
    >
      {calendar.data ? (
        <ActivityCalendar calendar={calendar.data} />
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

function ActivityCalendar({
  calendar,
}: {
  calendar: LearningCalendarResponse;
}) {
  const { days, timeZone, today } = calendar;
  const weeks = calendarWeeks(calendar);
  const months = monthLabels(weeks);
  const scrollRef = useRef<HTMLDivElement | null>(null);

  // The latest weeks matter most and are at the end.
  useEffect(() => {
    if (scrollRef.current) {
      scrollRef.current.scrollLeft = scrollRef.current.scrollWidth;
    }
  }, []);

  return (
    <div className="grid min-w-0 gap-5">
      <dl className="grid gap-3 sm:grid-cols-2">
        <Total
          label={formatCalendarDate(today, { month: "long", year: "numeric" })}
          total={totalFor(days, today.slice(0, 7))}
        />
        <Total
          label={`All of ${today.slice(0, 4)}`}
          total={totalFor(days, today.slice(0, 5))}
        />
      </dl>

      {/* Wider than a phone, so it must also scroll with the keyboard. */}
      <div
        aria-label="Learning calendar, scrollable"
        className="relative overflow-x-auto rounded-lg pb-2"
        ref={scrollRef}
        role="region"
        tabIndex={0}
      >
        <table className="border-separate border-spacing-[3px] text-[10px] text-[var(--muted)]">
          <caption className="sr-only">
            Activities per day over the last year. Each column is a week.
          </caption>
          <thead aria-hidden="true">
            <tr>
              <td />
              {months.map((month, week) => (
                <td className="relative h-4 p-0" key={week}>
                  <span className="absolute bottom-0 left-0">{month}</span>
                </td>
              ))}
            </tr>
          </thead>
          <tbody>
            {weekdays.map((name, weekday) => (
              <tr key={name}>
                <th className="pr-1 text-left font-normal" scope="row">
                  <span aria-hidden="true">
                    {weekday % 2 ? name.slice(0, 3) : ""}
                  </span>
                  <span className="sr-only">{name}</span>
                </th>
                {weeks.map((week, index) => {
                  const day = week[weekday];
                  if (!day) {
                    return <td className="p-0" key={index} />;
                  }
                  const label = `${formatCalendarDate(day.date, { dateStyle: "medium" })}: ${
                    day.count
                      ? countLabel(day.count, "activity", "activities")
                      : "no activity"
                  }`;
                  return (
                    <td className="p-0" key={index}>
                      <span
                        className={`relative block h-3 w-3 overflow-hidden rounded-[3px] ${levelStyles[activityLevel(day.count)]}`}
                        title={label}
                      >
                        <span className="sr-only">{label}</span>
                      </span>
                    </td>
                  );
                })}
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      <div className="grid gap-2 text-xs text-[var(--muted)]">
        <ul
          aria-label="Activities per day"
          className="flex flex-wrap gap-x-4 gap-y-1"
        >
          {legend.map((label, level) => (
            <li className="flex items-center gap-1.5" key={label}>
              <span
                aria-hidden="true"
                className={`h-3 w-3 rounded-[3px] ${levelStyles[level]}`}
              />
              {label}
            </li>
          ))}
        </ul>
        <p className="break-words">
          Your time zone: {timeZone.replaceAll("_", " ")}
        </p>
      </div>
    </div>
  );
}

function Total({ label, total }: { label: string; total: ActivityTotal }) {
  return (
    <div className="rounded-xl border border-[var(--line)] bg-[var(--panel-soft)] p-4">
      <dt className="text-xs font-semibold text-[var(--muted)]">{label}</dt>
      <dd className="mt-1 text-lg font-bold">
        {countLabel(total.days, "learning day", "learning days")}
        <span className="block text-xs font-semibold text-[var(--muted)]">
          {countLabel(total.activities, "activity", "activities")}
        </span>
      </dd>
    </div>
  );
}
