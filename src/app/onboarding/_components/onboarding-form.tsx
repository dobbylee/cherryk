import Link from "next/link";
import { useEffect, useRef } from "react";
import { ArrowRightIcon } from "@/app/_components/icons";
import { LevelField } from "@/app/_components/level-field";
import { TimeZoneField } from "@/app/_components/time-zone-field";
import type { AgeAnswer, useOnboarding } from "../_hooks/use-onboarding";

const ageAnswers: { label: string; value: AgeAnswer }[] = [
  { label: "I am 14 or older", value: "14_or_older" },
  { label: "I am under 14", value: "under_14" },
];

export function OnboardingForm({
  onboarding,
}: {
  onboarding: ReturnType<typeof useOnboarding>;
}) {
  const {
    age,
    error,
    handleSubmit,
    isSaving,
    level,
    returnedFrom,
    setAge,
    setLevel,
    setTimeZone,
    status,
    timeZone,
  } = onboarding;
  const isBusy = isSaving || status === "loading";
  const firstAgeRef = useRef<HTMLInputElement | null>(null);

  useEffect(() => {
    if (returnedFrom === "under-14") {
      firstAgeRef.current?.focus();
    }
  }, [returnedFrom]);

  return (
    <form
      className="grid gap-7"
      // Someone under 14 has nothing else to fill in.
      noValidate={age === "under_14"}
      onSubmit={handleSubmit}
    >
      <LevelField disabled={isBusy} onChange={setLevel} value={level} />
      <TimeZoneField
        disabled={isBusy}
        onChange={setTimeZone}
        value={timeZone}
      />
      <fieldset aria-describedby="age-help" disabled={isBusy}>
        <legend className="text-sm font-bold">Your age</legend>
        <p className="mt-1 text-sm leading-6 text-[var(--muted)]" id="age-help">
          CherryK is for people aged 14 or older. We don’t ask for your date of
          birth.
        </p>
        <div className="mt-3 grid gap-2 sm:grid-cols-2">
          {ageAnswers.map(({ label, value }, index) => (
            <label className="choice-card" key={value}>
              <input
                checked={age === value}
                name="age"
                onChange={() => setAge(value)}
                ref={index === 0 ? firstAgeRef : undefined}
                required
                type="radio"
                value={value}
              />
              <span className="text-sm font-bold">{label}</span>
            </label>
          ))}
        </div>
      </fieldset>

      <div className="border-t border-[var(--line)] pt-5">
        <div aria-live="polite">
          {error ? <p className="status-error mb-3">{error}</p> : null}
        </div>
        <p className="mb-3 text-sm leading-6 text-[var(--foreground-soft)]">
          By continuing, you agree to our{" "}
          <Link className="text-link" href="/terms">
            Terms of Service
          </Link>
          .
        </p>
        <button
          className="button-primary w-full sm:w-fit sm:min-w-44"
          disabled={isBusy}
          type="submit"
        >
          {isSaving ? (
            "Saving..."
          ) : (
            <>
              Continue
              <ArrowRightIcon className="h-4 w-4" />
            </>
          )}
        </button>
        <p className="mt-3 text-sm leading-6 text-[var(--muted)]">
          Our{" "}
          <Link className="text-link" href="/privacy">
            Privacy Notice
          </Link>{" "}
          explains how we use your data. We recently updated both documents.
        </p>
      </div>
    </form>
  );
}
