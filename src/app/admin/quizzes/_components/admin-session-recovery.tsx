"use client";

import { useRouter } from "next/navigation";
import { useEffect, useState, useTransition } from "react";
import { refreshSession, type RefreshOutcome } from "@/lib/api/sessionRefresh";
import {
  AdminAccessMessage,
  SIGN_IN_LABEL,
  SIGN_IN_MESSAGE,
} from "./admin-access-message";

// The server cannot refresh cookies while rendering, so the browser refreshes
// once and asks the server to check admin access again. Every state renders
// AdminAccessMessage so its live region stays mounted and announces the change.
export function AdminSessionRecovery() {
  const router = useRouter();
  const [attempt, setAttempt] = useState(0);
  const [outcome, setOutcome] = useState<RefreshOutcome | null>(null);
  const [isRechecking, startRecheck] = useTransition();

  useEffect(() => {
    let active = true;
    void refreshSession().then((result) => {
      if (!active) {
        return;
      }
      setOutcome(result);
      if (result === "renewed") {
        startRecheck(() => router.refresh());
      }
    });
    return () => {
      active = false;
    };
  }, [attempt, router]);

  if (outcome === null || isRechecking) {
    return <AdminAccessMessage message="Checking your sign-in..." />;
  }

  switch (outcome) {
    case "unavailable":
      return (
        <AdminAccessMessage
          action={
            <button
              className="button-primary w-full"
              onClick={() => {
                setOutcome(null);
                setAttempt((current) => current + 1);
              }}
              type="button"
            >
              Try again
            </button>
          }
          message="We couldn't confirm your sign-in. Please try again."
        />
      );
    case "revoked":
      return (
        <AdminAccessMessage
          homeLabel={SIGN_IN_LABEL}
          message="For your security, please sign in again."
        />
      );
    // Still mounted after the recheck: the server answered 401 again.
    case "renewed":
    case "signed-out":
      return (
        <AdminAccessMessage
          homeLabel={SIGN_IN_LABEL}
          message={SIGN_IN_MESSAGE}
        />
      );
  }
}
