"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { fetchAccount, updateAccount } from "@/lib/api/account";
import type {
  AccountResponse,
  AccountUpdateRequest,
} from "@/lib/contracts/account";
import { invalidateLatestRequest, runLatestRequest } from "@/lib/latestRequest";
import { describeSettingsError } from "@/lib/settingsError";

type Notice = { text: string; tone: "error" | "neutral" | "success" };

export function useAccountSettings(
  userId: string,
  { endSessionOn401, isStillSignedInAs, refresh }: AuthSession,
) {
  const [account, setAccount] = useState<AccountResponse | null>(null);
  const [hasLoadError, setHasLoadError] = useState(false);
  const [changes, setChanges] = useState<AccountUpdateRequest>({});
  const [isSaving, setIsSaving] = useState(false);
  const [notice, setNotice] = useState<Notice | null>(null);
  const loadTracker = useRef(0);

  const load = useCallback(async () => {
    const result = await runLatestRequest(loadTracker, fetchAccount);
    if (result.status === "success") {
      setAccount(result.value);
    } else if (result.status === "error" && !endSessionOn401(result.error)) {
      setHasLoadError(true);
    }
  }, [endSessionOn401]);

  useEffect(() => {
    void load();
    return () => invalidateLatestRequest(loadTracker);
  }, [load]);

  async function save() {
    if (!account || isSaving) {
      return;
    }
    const level = changes.level === account.level ? undefined : changes.level;
    const timeZone =
      changes.timeZone === account.timeZone ? undefined : changes.timeZone;
    if (!level && !timeZone) {
      setNotice({ text: "There are no changes to save.", tone: "neutral" });
      return;
    }

    setIsSaving(true);
    setNotice(null);
    try {
      if (!(await isStillSignedInAs(userId, "Nothing was saved."))) {
        return;
      }
      // Show the answer: the server replaces old time zone names.
      setAccount(await updateAccount({ level, timeZone }));
      setChanges({});
      setNotice({ text: "Your settings are saved.", tone: "success" });
    } catch (error) {
      if (!endSessionOn401(error)) {
        setNotice({ text: describeSettingsError(error), tone: "error" });
      }
    } finally {
      setIsSaving(false);
    }
  }

  return {
    account,
    change: (change: AccountUpdateRequest) => {
      setChanges((current) => ({ ...current, ...change }));
      setNotice(null);
    },
    hasLoadError,
    isSaving,
    level: changes.level ?? account?.level ?? "beginner",
    notice,
    reload: () => {
      setHasLoadError(false);
      // The account may have changed since the page was opened.
      void refresh();
      void load();
    },
    save,
    timeZone: changes.timeZone ?? account?.timeZone ?? null,
  };
}
