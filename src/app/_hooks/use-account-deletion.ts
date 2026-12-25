"use client";

import { useRouter } from "next/navigation";
import { useState } from "react";
import {
  checkAccountDeletion,
  requestAccountDeletion,
  type AccountDeletionOutcome,
} from "@/lib/accountDeletion";
import { setSignedOutNotice } from "./use-auth-session";

type DeletionState = {
  status: "idle" | "deleting" | "checking" | "unknown";
  message: string | null;
};

export type AccountDeletion = ReturnType<typeof useAccountDeletion>;

export function useAccountDeletion() {
  const router = useRouter();
  const [state, setState] = useState<DeletionState>({
    status: "idle",
    message: null,
  });

  function settle(outcome: AccountDeletionOutcome) {
    switch (outcome) {
      case "deleted":
        setSignedOutNotice(
          "Your account and all of your records have been deleted.",
          "success",
        );
        break;
      case "probably-deleted":
        setSignedOutNotice(
          "You’re signed out, and your account appears to have been deleted.",
          "neutral",
        );
        break;
      case "signed-out":
        setSignedOutNotice(
          "You were signed out, so we couldn’t confirm that your account was deleted. Sign in again to check.",
          "neutral",
        );
        break;
      case "not-deleted":
        setState({
          status: "idle",
          message:
            "Your account hasn’t been deleted. Please wait a moment and try again.",
        });
        return;
      case "unknown":
        setState({
          status: "unknown",
          message:
            "We couldn’t confirm whether your account was deleted. Please check again before you do anything else.",
        });
        return;
    }
    // Stay busy until the home page replaces this one.
    router.replace("/");
  }

  return {
    ...state,
    isBusy: state.status === "deleting" || state.status === "checking",
    requestDeletion: async () => {
      setState({ status: "deleting", message: null });
      settle(await requestAccountDeletion());
    },
    checkAgain: async () => {
      setState({ status: "checking", message: null });
      settle(await checkAccountDeletion());
    },
    clearMessage: () => setState({ status: "idle", message: null }),
  };
}
