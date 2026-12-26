"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { invalidateLatestRequest, runLatestRequest } from "@/lib/latestRequest";

type Page<T> = { items: T[]; nextCursor: string | null };

/** fetchPage must keep its identity between renders. For opensLater see useSectionData. */
export function usePagedList<T>(
  userId: string,
  { endSessionOn401, isStillSignedInAs }: AuthSession,
  fetchPage: (cursor: string | null) => Promise<Page<T>>,
  { opensLater = false } = {},
) {
  const [page, setPage] = useState<Page<T> | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [hasError, setHasError] = useState(false);
  const tracker = useRef(0);

  const load = useCallback(
    async (cursor: string | null, isConfirmed: boolean) => {
      const result = await runLatestRequest(tracker, async () =>
        // Another account must never continue the list of this one.
        isConfirmed || (await isStillSignedInAs(userId))
          ? fetchPage(cursor)
          : null,
      );
      if (result.status === "stale") {
        return;
      }
      setIsLoading(false);
      if (result.status === "error") {
        if (!endSessionOn401(result.error)) {
          setHasError(true);
        }
        return;
      }
      const next = result.value;
      if (next) {
        setPage((current) => ({
          items: cursor
            ? [...(current?.items ?? []), ...next.items]
            : next.items,
          nextCursor: next.nextCursor,
        }));
      }
    },
    [endSessionOn401, fetchPage, isStillSignedInAs, userId],
  );

  useEffect(() => {
    void load(null, !opensLater);
    return () => invalidateLatestRequest(tracker);
  }, [load, opensLater]);

  /** Loads the next page, or the first one again after it failed. */
  function loadMore() {
    if (isLoading) {
      return;
    }
    setIsLoading(true);
    setHasError(false);
    void load(page?.nextCursor ?? null, false);
  }

  function removeWhere(matches: (item: T) => boolean) {
    setPage(
      (current) =>
        current && {
          ...current,
          items: current.items.filter((item) => !matches(item)),
        },
    );
  }

  return {
    hasError,
    hasMore: Boolean(page?.nextCursor),
    isLoading,
    items: page?.items ?? null,
    loadMore,
    removeWhere,
  };
}
