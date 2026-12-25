"use client";

import { usePathname, useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import { fetchCurrentUser, login, logout } from "@/lib/api/auth";
import { ApiRequestError } from "@/lib/api/client";
import { resolveAuthSession } from "@/lib/authSession";
import type { AuthUser } from "@/lib/contracts/auth";
import { invalidateLatestRequest, runLatestRequest } from "@/lib/latestRequest";

export type AuthSession = ReturnType<typeof useAuthSession>;
export type MessageTone = "error" | "neutral" | "success";

type AuthSessionState = {
  status:
    | "loading"
    | "authenticated"
    | "onboarding-required"
    | "signed-out"
    | "unavailable";
  // Null until onboarding is done, so pages send no request that would be refused.
  user: AuthUser | null;
  onboardingUser: AuthUser | null;
  message: string | null;
  messageTone: MessageTone;
};

const initialState: AuthSessionState = {
  status: "loading",
  user: null,
  onboardingUser: null,
  message: null,
  messageTone: "error",
};

// Protected pages redirect home when signed out. Keep the reason so the home
// page can show it after the cookies are gone.
let pendingNotice: {
  message: string;
  tone: MessageTone;
  // Shown once on the next page that stays open, even while signed in.
  isForSignedIn: boolean;
} | null = null;

export function setSignedOutNotice(message: string, tone: MessageTone) {
  pendingNotice = { message, tone, isForSignedIn: false };
}

/** Refresh the session afterwards to show the account that is signed in now. */
export function setAccountChangedNotice(message: string) {
  pendingNotice = { message, tone: "neutral", isForSignedIn: true };
}

export function useAuthSession() {
  const router = useRouter();
  const isOnboardingPage = usePathname() === "/onboarding";
  const [session, setSession] = useState(initialState);
  const requestRef = useRef(0);

  const refresh = useCallback(async () => {
    setSession((current) => ({
      ...current,
      status: "loading",
      message: null,
    }));
    const result = await runLatestRequest(requestRef, () =>
      resolveAuthSession(fetchCurrentUser),
    );
    if (result.status !== "success") {
      return;
    }

    const resolved = result.value;
    if (
      resolved.status === "authenticated" ||
      resolved.status === "onboarding-required"
    ) {
      const isReady = resolved.status === "authenticated";
      const notice = pendingNotice?.isForSignedIn ? pendingNotice : null;
      const willRedirect = isReady === isOnboardingPage;
      if (!notice || !willRedirect) {
        pendingNotice = null;
      }
      setSession({
        status: resolved.status,
        message: notice?.message ?? null,
        messageTone: notice?.tone ?? "error",
        user: isReady ? resolved.user : null,
        onboardingUser: isReady ? null : resolved.user,
      });
      return;
    }

    if (resolved.status === "signed-out" && resolved.message) {
      setSignedOutNotice(resolved.message, "error");
    }
    setSession({
      ...initialState,
      status: resolved.status,
      message: resolved.message ?? pendingNotice?.message ?? null,
      messageTone: resolved.message
        ? "error"
        : (pendingNotice?.tone ?? "error"),
    });
  }, [isOnboardingPage]);

  useEffect(() => {
    void refresh();
    return () => invalidateLatestRequest(requestRef);
  }, [refresh]);

  const mustLeaveForOnboarding =
    session.status === "onboarding-required" && !isOnboardingPage;
  useEffect(() => {
    if (mustLeaveForOnboarding) {
      router.replace("/onboarding");
    }
  }, [mustLeaveForOnboarding, router]);

  /** The client already tried to refresh, so a 401 from any request is final. */
  const endSessionOn401 = useCallback((error: unknown, notice?: string) => {
    if (!(error instanceof ApiRequestError) || error.status !== 401) {
      return false;
    }
    if (error.code === "session_revoked") {
      setSignedOutNotice(error.message, "error");
    } else if (notice) {
      setSignedOutNotice(notice, "neutral");
    }
    invalidateLatestRequest(requestRef);
    setSession({ ...initialState, status: "signed-out" });
    return true;
  }, []);

  /**
   * Another tab can sign in to a different account. Then this tells the person
   * that nothing was saved, and shows the current account.
   */
  const isStillSignedInAs = useCallback(
    async (userId: string) => {
      const { user } = await fetchCurrentUser();
      // When signed out, the request itself answers 401.
      if (!user || user.id === userId) {
        return true;
      }
      setAccountChangedNotice(
        "This browser is now signed in to a different account, so nothing was saved.",
      );
      void refresh();
      return false;
    },
    [refresh],
  );

  const signIn = useCallback(async () => {
    invalidateLatestRequest(requestRef);
    setSession((current) => ({
      ...current,
      status: "loading",
      message: null,
    }));
    try {
      login();
    } catch (error) {
      setSession((current) => ({
        ...current,
        status: "unavailable",
        messageTone: "error",
        message: error instanceof Error ? error.message : "Sign-in failed.",
      }));
    }
  }, []);

  const signOut = useCallback(async () => {
    setSession((current) => ({
      ...current,
      status: "loading",
      message: null,
    }));
    const result = await runLatestRequest(requestRef, logout);
    if (result.status === "success") {
      pendingNotice = null;
      setSession({ ...initialState, status: "signed-out" });
      return true;
    }
    if (result.status === "error") {
      setSession((current) => ({
        ...current,
        status: "unavailable",
        messageTone: "error",
        message:
          result.error instanceof Error
            ? result.error.message
            : "Logout failed.",
      }));
    }
    return false;
  }, []);

  return {
    ...session,
    endSessionOn401,
    isStillSignedInAs,
    refresh,
    signIn,
    signOut,
  };
}
