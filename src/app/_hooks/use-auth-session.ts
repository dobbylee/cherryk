"use client";

import { usePathname, useRouter } from "next/navigation";
import { useCallback, useEffect, useRef, useState } from "react";
import { fetchCurrentUser, login, logout } from "@/lib/api/auth";
import { ApiRequestError } from "@/lib/api/client";
import { resolveAuthSession } from "@/lib/authSession";
import type { AuthUser } from "@/lib/contracts/auth";
import { invalidateLatestRequest, runLatestRequest } from "@/lib/latestRequest";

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
let signedOutNotice: { message: string; tone: MessageTone } | null = null;

export function setSignedOutNotice(message: string, tone: MessageTone) {
  signedOutNotice = { message, tone };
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
      signedOutNotice = null;
      const isReady = resolved.status === "authenticated";
      setSession({
        ...initialState,
        status: resolved.status,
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
      message: resolved.message ?? signedOutNotice?.message ?? null,
      messageTone: resolved.message
        ? "error"
        : (signedOutNotice?.tone ?? "error"),
    });
  }, []);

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
  const endSessionOn401 = useCallback((error: unknown) => {
    if (!(error instanceof ApiRequestError) || error.status !== 401) {
      return false;
    }
    if (error.code === "session_revoked") {
      setSignedOutNotice(error.message, "error");
    }
    invalidateLatestRequest(requestRef);
    setSession({ ...initialState, status: "signed-out" });
    return true;
  }, []);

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
      signedOutNotice = null;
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
    refresh,
    signIn,
    signOut,
  };
}
