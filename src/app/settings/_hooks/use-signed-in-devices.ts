"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { fetchAccountSessions, signOutAccountSession } from "@/lib/api/account";
import { ApiRequestError } from "@/lib/api/client";
import type { AccountSessionsResponse } from "@/lib/contracts/account";
import { invalidateLatestRequest, runLatestRequest } from "@/lib/latestRequest";

export type SignedInDevice = AccountSessionsResponse["sessions"][number];

type Notice = { text: string; tone: "error" | "success" };

export function useSignedInDevices(
  endSessionOn401: (error: unknown) => boolean,
) {
  const [devices, setDevices] = useState<SignedInDevice[] | null>(null);
  const [hasLoadError, setHasLoadError] = useState(false);
  const [signingOutId, setSigningOutId] = useState<string | null>(null);
  const [notice, setNotice] = useState<Notice | null>(null);
  const loadTracker = useRef(0);

  const load = useCallback(async () => {
    const result = await runLatestRequest(loadTracker, fetchAccountSessions);
    if (result.status === "success") {
      setDevices(result.value.sessions);
    } else if (result.status === "error" && !endSessionOn401(result.error)) {
      setHasLoadError(true);
    }
  }, [endSessionOn401]);

  useEffect(() => {
    void load();
    return () => invalidateLatestRequest(loadTracker);
  }, [load]);

  /** Returns true when the device left the list. */
  async function signOutDevice(device: SignedInDevice) {
    if (signingOutId !== null) {
      return false;
    }
    setSigningOutId(device.id);
    setNotice(null);
    try {
      await signOutAccountSession(device.id).catch((error: unknown) => {
        // The device is already signed out, which is what was asked for.
        if (
          !(error instanceof ApiRequestError) ||
          error.code !== "session_not_found"
        ) {
          throw error;
        }
      });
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
      void load();
    },
    signingOutId,
    signOutDevice,
  };
}
