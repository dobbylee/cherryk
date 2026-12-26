"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { invalidateLatestRequest, runLatestRequest } from "@/lib/latestRequest";

/**
 * Loads one section of the page. fetchData must keep its identity between renders.
 * opensLater is for a section that appears after the page: another tab can have signed
 * in to a different account by then, so even its first load confirms the account.
 * A failed load leaves no data, so that old values never pass for current ones.
 */
export function useSectionData<T>(
  userId: string,
  { endSessionOn401, isStillSignedInAs }: AuthSession,
  fetchData: () => Promise<T>,
  { opensLater = false } = {},
) {
  const [data, setData] = useState<T | null>(null);
  const [error, setError] = useState<unknown>(null);
  const tracker = useRef(0);

  const load = useCallback(
    async (isConfirmed: boolean) => {
      const result = await runLatestRequest(tracker, async () =>
        isConfirmed || (await isStillSignedInAs(userId)) ? fetchData() : null,
      );
      if (result.status === "success") {
        if (result.value !== null) {
          setError(null);
          setData(result.value);
        }
      } else if (result.status === "error" && !endSessionOn401(result.error)) {
        setData(null);
        setError(result.error ?? new Error("Loading failed."));
      }
    },
    [endSessionOn401, fetchData, isStillSignedInAs, userId],
  );

  useEffect(() => {
    void load(!opensLater);
    return () => invalidateLatestRequest(tracker);
  }, [load, opensLater]);

  const reload = useCallback(() => {
    setError(null);
    void load(false);
  }, [load]);

  return { data, error, reload };
}
