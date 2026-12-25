"use client";

import { useRouter } from "next/navigation";
import { useState, type FormEvent } from "react";
import {
  setAccountChangedNotice,
  type AuthSession,
} from "@/app/_hooks/use-auth-session";
import { completeOnboarding } from "@/lib/api/account";
import { ApiRequestError } from "@/lib/api/client";
import type { AuthUser } from "@/lib/contracts/auth";
import type { UserLevel } from "@/lib/contracts/common";
import { describeSettingsError } from "@/lib/settingsError";
import { browserTimeZone } from "@/lib/timeZones";

export type AgeAnswer = "14_or_older" | "under_14";
export type DeletionReason = "under-14" | "cancel";

export function useOnboarding(
  user: AuthUser,
  { endSessionOn401, refresh }: AuthSession,
) {
  const router = useRouter();
  const [level, setLevel] = useState<UserLevel>(user.level);
  const [timeZone, setTimeZone] = useState(
    () => user.timeZone ?? browserTimeZone(),
  );
  const [age, setAge] = useState<AgeAnswer | null>(null);
  const [deletionReason, setDeletionReason] = useState<DeletionReason | null>(
    null,
  );
  // Where the keyboard focus belongs after going back to the form.
  const [returnedFrom, setReturnedFrom] = useState<DeletionReason | null>(null);
  const [isSaving, setIsSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);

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
      await completeOnboarding({ userId: user.id, level, timeZone, age });
      // Stay busy until the home page replaces this one.
      router.replace("/");
    } catch (caught) {
      setIsSaving(false);
      if (
        caught instanceof ApiRequestError &&
        caught.code === "account_changed"
      ) {
        setAccountChangedNotice("Nothing was saved.");
        void refresh();
        return;
      }
      if (
        !endSessionOn401(
          caught,
          "You were signed out before your setup was saved. Please sign in again.",
        )
      ) {
        setError(describeSettingsError(caught));
      }
    }
  }

  return {
    age,
    cancelOnboarding: () => askToDelete("cancel"),
    deletionReason,
    error,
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
