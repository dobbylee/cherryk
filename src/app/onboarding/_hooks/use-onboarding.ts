"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState, type FormEvent } from "react";
import { useAuthSession } from "@/app/_hooks/use-auth-session";
import { completeOnboarding } from "@/lib/api/account";
import type { UserLevel } from "@/lib/contracts/common";
import { describeSettingsError } from "@/lib/settingsError";
import { browserTimeZone } from "@/lib/timeZones";

export type AgeAnswer = "14_or_older" | "under_14";
type DeletionReason = "under-14" | "cancel";

export function useOnboarding() {
  const router = useRouter();
  const session = useAuthSession();
  const { endSessionOn401, onboardingUser, signOut, status } = session;
  const [chosenLevel, setLevel] = useState<UserLevel | null>(null);
  const [chosenTimeZone, setTimeZone] = useState<string | null>(null);
  const [age, setAge] = useState<AgeAnswer | null>(null);
  const [deletionReason, setDeletionReason] = useState<DeletionReason | null>(
    null,
  );
  // Where the keyboard focus belongs after going back to the form.
  const [returnedFrom, setReturnedFrom] = useState<DeletionReason | null>(null);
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

  function askToDelete(reason: DeletionReason) {
    setError(null);
    setDeletionReason(reason);
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (age === "under_14") {
      askToDelete("under-14");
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
    cancelOnboarding: () => askToDelete("cancel"),
    deletionReason,
    error,
    handleLogout: async () => {
      if (await signOut()) {
        router.replace("/");
      }
    },
    handleSubmit,
    isSaving,
    level,
    returnedFrom,
    returnToForm: () => {
      if (deletionReason === "under-14") {
        // The wrong answer must not be sent again by accident.
        setAge(null);
      }
      setReturnedFrom(deletionReason);
      setDeletionReason(null);
    },
    setAge,
    setLevel,
    setTimeZone,
    timeZone,
  };
}
