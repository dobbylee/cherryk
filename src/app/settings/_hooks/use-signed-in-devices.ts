"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { fetchAccountSessions, signOutAccountSession } from "@/lib/api/account";
import { ApiRequestError } from "@/lib/api/client";
import type { AccountSessionsResponse } from "@/lib/contracts/account";
import { invalidateLatestRequest, runLatestRequest } from "@/lib/latestRequest";

export type SignedInDevice = AccountSessionsResponse["sessions"][number];

type Notice = { text: string; tone: "error" | "success" };

export function useSignedInDevices(
  userId: string,
  { endSessionOn401, isStillSignedInAs }: AuthSession,
) {
  const [devices, setDevices] = useState<SignedInDevice[] | null>(null);
  const [hasLoadError, setHasLoadError] = useState(false);
  const [signingOutId, setSigningOutId] = useState<string | null>(null);
  const [notice, setNotice] = useState<Notice | null>(null);
  const loadTracker = useRef(0);

  const load = useCallback(
    async (isRetry: boolean) => {
      const result = await runLatestRequest(loadTracker, async () =>
        // The account may have changed since the page was opened.
        isRetry && !(await isStillSignedInAs(userId))
          ? null
          : fetchAccountSessions(),
      );
      if (result.status === "success") {
        if (result.value) {
          setDevices(result.value.sessions);
        }
      } else if (result.status === "error" && !endSessionOn401(result.error)) {
        setHasLoadError(true);
      }
    },
    [endSessionOn401, isStillSignedInAs, userId],
  );

  useEffect(() => {
    void load(false);
    return () => invalidateLatestRequest(loadTracker);
  }, [load]);

  /** Returns false when another account is signed in now. */
  async function endDeviceSession(sessionId: string) {
    try {
      await signOutAccountSession(sessionId);
      return true;
    } catch (error) {
      if (
        !(error instanceof ApiRequestError) ||
        error.code !== "session_not_found"
      ) {
        throw error;
      }
      // Either the device is already signed out, or the list belongs to an
      // account that this browser is no longer signed in to.
      return isStillSignedInAs(userId, "No other device was signed out.");
    }
  }

  /** Returns true when the device left the list. */
  async function signOutDevice(device: SignedInDevice) {
    if (signingOutId !== null) {
      return false;
    }
    setSigningOutId(device.id);
    setNotice(null);
    try {
      if (!(await endDeviceSession(device.id))) {
        return false;
      }
      setDevices(
        (current) => current?.filter(({ id }) => id !== device.id) ?? null,
      );
      setNotice({
        text: `${device.deviceName} is signed out.`,
        tone: "success",
      });
      return true;
    } catch (error) {
      if (!endSessionOn401(error)) {
        setNotice({
          text: `We couldn’t confirm that ${device.deviceName} is signed out. Please try again.`,
          tone: "error",
        });
      }
      return false;
    } finally {
      setSigningOutId(null);
    }
  }

  return {
    devices,
    hasLoadError,
    notice,
    reload: () => {
      setHasLoadError(false);
      void load(true);
    },
    signingOutId,
    signOutDevice,
  };
}
