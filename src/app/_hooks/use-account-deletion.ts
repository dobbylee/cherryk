"use client";

import { useRouter } from "next/navigation";
import { useRef, useState } from "react";
import {
  checkAccountDeletion,
  requestAccountDeletion,
  type AccountDeletionOutcome,
} from "@/lib/accountDeletion";
import {
  setAccountChangedNotice,
  setSignedOutNotice,
  type AuthSession,
} from "./use-auth-session";

type DeletionState = {
  // While unclear, the only next step is to check again.
  status: "idle" | "deleting" | "checking" | "unclear";
  message: string | null;
};

export type AccountDeletion = ReturnType<typeof useAccountDeletion>;

export function useAccountDeletion(
  userId: string,
  refreshSession: AuthSession["refresh"],
) {
  const router = useRouter();
  const hadUnclearAnswer = useRef(false);
  const [state, setState] = useState<DeletionState>({
    status: "idle",
    message: null,
  });

  function leaveSignedOut(message: string, tone: "neutral" | "success") {
    setSignedOutNotice(message, tone);
    // Stay busy until the home page replaces this one.
    router.replace("/");
  }

  function showCurrentAccount(message: string) {
    setAccountChangedNotice(message);
    setState({ status: "idle", message: null });
    void refreshSession();
  }

  function settle(outcome: AccountDeletionOutcome, isRecheck: boolean) {
    switch (outcome) {
      case "deleted":
        return leaveSignedOut(
          "Your account and all of your records have been deleted.",
          "success",
        );
      case "probably-deleted":
        return leaveSignedOut(
          "You’re signed out, and your account appears to have been deleted.",
          "neutral",
        );
      case "signed-out":
        return leaveSignedOut(
          "You were signed out, so we couldn’t confirm that your account was deleted. If it was, signing in again creates a new account.",
          "neutral",
        );
      case "account-changed":
        return showCurrentAccount(
          "This browser is now signed in to a different account, so we didn’t delete anything.",
        );
      case "account-changed-unclear":
        return showCurrentAccount(
          "This browser is now signed in to a different account. We couldn’t confirm whether the previous account was deleted.",
        );
      case "not-deleted":
        return setState({
          status: "idle",
          message: "Your account hasn’t been deleted. Please try again.",
        });
      case "still-there":
        hadUnclearAnswer.current = true;
        return setState(
          isRecheck
            ? {
                status: "idle",
                message:
                  "Your account still appears to be there. You can try to delete it again.",
              }
            : {
                status: "unclear",
                message:
                  "Your account doesn’t appear to be deleted yet. Wait a moment, then check again.",
              },
        );
      case "unknown":
        hadUnclearAnswer.current = true;
        return setState({
          status: "unclear",
          message:
            "We couldn’t confirm whether your account was deleted. Please check again before you do anything else.",
        });
    }
  }

  return {
    ...state,
    isBusy: state.status === "deleting" || state.status === "checking",
    /** Leaving now would hide what happened to the account. */
    mustStay: state.status !== "idle",
    requestDeletion: async () => {
      setState({ status: "deleting", message: null });
      settle(
        await requestAccountDeletion(userId, hadUnclearAnswer.current),
        false,
      );
    },
    checkAgain: async () => {
      setState({ status: "checking", message: null });
      settle(await checkAccountDeletion(userId), true);
    },
    clearMessage: () => setState({ status: "idle", message: null }),
  };
}
