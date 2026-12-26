"use client";

import { useEffect, useState } from "react";
import { fetchLearningRhythm } from "@/lib/api/learning";
import type { LearningRhythmResponse } from "@/lib/contracts/learning";
import { browserTimeZone, localDate } from "@/lib/timeZones";

type RhythmState =
  | { status: "loading" }
  | { status: "error" }
  | { status: "ready"; data: LearningRhythmResponse };

/** Days are counted in the time zone of the account, not of this device. */
export function useLearningRhythm(accountTimeZone: string | null) {
  const [state, setState] = useState<RhythmState>({ status: "loading" });
  const [retry, setRetry] = useState(0);

  useEffect(() => {
    let controller: AbortController | undefined;
    // The answer corrects this if another tab or device changed the setting.
    let countedZone = accountTimeZone;
    let countedDay = "";
    let disposed = false;

    async function load(force: boolean) {
      // Not the time of the answer: one from before midnight must be asked again after it.
      const requestedAt = new Date();
      const day = localDate(countedZone, requestedAt);
      if (!force && day === countedDay) return;
      countedDay = day;
      controller?.abort();
      const request = new AbortController();
      controller = request;
      setState({ status: "loading" });
      try {
        const data = await fetchLearningRhythm(
          accountTimeZone ?? browserTimeZone() ?? "UTC",
          request.signal,
        );
        if (!disposed && !request.signal.aborted) {
          countedZone = data.timeZone;
          countedDay = localDate(countedZone, requestedAt);
          setState({ status: "ready", data });
        }
      } catch {
        if (!disposed && !request.signal.aborted) setState({ status: "error" });
      }
    }

    const refresh = () => {
      void load(true);
    };
    const onVisibility = () => {
      if (document.visibilityState === "visible") refresh();
    };
    const interval = window.setInterval(() => {
      if (document.visibilityState === "visible") void load(false);
    }, 60_000);
    window.addEventListener("focus", refresh);
    document.addEventListener("visibilitychange", onVisibility);
    void load(true);
    return () => {
      disposed = true;
      controller?.abort();
      window.clearInterval(interval);
      window.removeEventListener("focus", refresh);
      document.removeEventListener("visibilitychange", onVisibility);
    };
  }, [accountTimeZone, retry]);

  return { state, retry: () => setRetry((value) => value + 1) };
}
