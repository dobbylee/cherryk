"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState, type FormEvent } from "react";
import { useAuthSession } from "@/app/_hooks/use-auth-session";
import { completeOnboarding } from "@/lib/api/account";
import type { UserLevel } from "@/lib/contracts/common";
import { describeSettingsError } from "@/lib/settingsError";
import { browserTimeZone } from "@/lib/timeZones";

export type AgeAnswer = "14_or_older" | "under_14";

export function useOnboarding() {
  const router = useRouter();
  const session = useAuthSession();
  const { endSessionOn401, onboardingUser, signOut, status } = session;
  const [chosenLevel, setLevel] = useState<UserLevel | null>(null);
  const [chosenTimeZone, setTimeZone] = useState<string | null>(null);
  const [age, setAge] = useState<AgeAnswer | null>(null);
  const [step, setStep] = useState<"form" | "under-14" | "form-again">("form");
  const [isSaving, setIsSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const level = chosenLevel ?? onboardingUser?.level ?? "beginner";
  const timeZone =
    chosenTimeZone ?? onboardingUser?.timeZone ?? browserTimeZone();

  useEffect(() => {
    if (status === "signed-out" || status === "authenticated") {
      router.replace("/");
    }
  }, [router, status]);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (age === "under_14") {
      setError(null);
      setStep("under-14");
      return;
    }
    if (isSaving || !timeZone || !age) {
      return;
    }

    setIsSaving(true);
    setError(null);
    try {
      await completeOnboarding({ level, timeZone, age });
      // Stay busy until the home page replaces this one.
      router.replace("/");
    } catch (caught) {
      setIsSaving(false);
      if (!endSessionOn401(caught)) {
        setError(describeSettingsError(caught));
      }
    }
  }

  return {
    ...session,
    age,
    error,
    handleLogout: async () => {
      if (await signOut()) {
        router.replace("/");
      }
    },
    handleSubmit,
    isSaving,
    level,
    /** Clears the answer, so the wrong one is not sent again by accident. */
    returnToForm: () => {
      setAge(null);
      setStep("form-again");
    },
    setAge,
    setLevel,
    setTimeZone,
    step,
    timeZone,
  };
}
