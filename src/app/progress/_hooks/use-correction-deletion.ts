"use client";

import { useRef, useState } from "react";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { ApiRequestError } from "@/lib/api/client";
import { deleteCorrection } from "@/lib/api/corrections";

type Step = "idle" | "confirming" | "deleting";

/** onGone runs when the correction no longer exists, whoever deleted it. */
export function useCorrectionDeletion(
  correctionId: string,
  userId: string,
  { endSessionOn401, isStillSignedInAs }: AuthSession,
  {
    onBusyChange,
    onGone,
  }: {
    onBusyChange: (isBusy: boolean) => void;
    onGone: (result: string) => void;
  },
) {
  const [step, setStep] = useState<Step>("idle");
  const [errorMessage, setErrorMessage] = useState<string | null>(null);
  const isDeleting = useRef(false);

  /** Returns false when another account is signed in now. */
  async function deleteOwn() {
    try {
      await deleteCorrection(correctionId);
      return true;
    } catch (error) {
      if (
        !(error instanceof ApiRequestError) ||
        error.code !== "correction_not_found"
      ) {
        throw error;
      }
      // Either it is already deleted, or it belongs to an account that this
      // browser is no longer signed in to.
      return isStillSignedInAs(userId, "Nothing was deleted.");
    }
  }

  async function confirm() {
    if (isDeleting.current) {
      return;
    }
    isDeleting.current = true;
    onBusyChange(true);
    setStep("deleting");
    setErrorMessage(null);
    try {
      if (await deleteOwn()) {
        onGone("The correction is deleted.");
      }
    } catch (error) {
      if (!endSessionOn401(error)) {
        setErrorMessage(
          "We couldn’t confirm that this correction is deleted. Please try again.",
        );
        setStep("confirming");
      }
    } finally {
      isDeleting.current = false;
      onBusyChange(false);
    }
  }

  return {
    cancel: () => {
      setErrorMessage(null);
      setStep("idle");
    },
    confirm,
    errorMessage,
    start: () => setStep("confirming"),
    step,
  };
}
