"use client";

import { useState } from "react";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { exportAccountData } from "@/lib/api/account";
import { ApiRequestError } from "@/lib/api/client";

const FILE_NAME = "cherryk-data.json";

type DownloadStatus = "idle" | "loading" | "done" | "error" | "limited";

const MESSAGES: Partial<Record<DownloadStatus, string>> = {
  done: `${FILE_NAME} is ready in your downloads.`,
  error: "We couldn’t prepare your file. Please try again.",
  limited:
    "You’ve asked for this file several times in the last hour. Please try again later.",
};

/**
 * onBusyChange lets the page hold back a deletion: the file is saved only while the
 * account still exists, so deleting it meanwhile would lose the copy.
 */
export function DownloadDataButton({
  disabled = false,
  onBusyChange,
  session: { endSessionOn401, isStillSignedInAs },
  userId,
}: {
  disabled?: boolean;
  onBusyChange: (isBusy: boolean) => void;
  session: AuthSession;
  userId: string;
}) {
  const [status, setStatus] = useState<DownloadStatus>("idle");

  async function handleDownload() {
    setStatus("loading");
    onBusyChange(true);
    try {
      const file = await exportAccountData();
      // Checked last, so that another account's data is never saved as this one's.
      if (await isStillSignedInAs(userId, "Nothing was downloaded.")) {
        saveFile(file);
        setStatus("done");
      } else {
        setStatus("idle");
      }
    } catch (error) {
      if (!endSessionOn401(error)) {
        const isLimited =
          error instanceof ApiRequestError && error.code === "rate_limited";
        setStatus(isLimited ? "limited" : "error");
      }
    } finally {
      onBusyChange(false);
    }
  }

  return (
    <div className="grid justify-items-start gap-2">
      <button
        className="button-secondary"
        disabled={disabled || status === "loading"}
        onClick={() => void handleDownload()}
        type="button"
      >
        {status === "loading" ? "Preparing your file..." : "Download my data"}
      </button>
      <p
        className={`text-sm leading-6 ${
          status === "error" ? "text-[var(--danger)]" : "text-[var(--muted)]"
        }`}
        role="status"
      >
        {MESSAGES[status]}
      </p>
    </div>
  );
}

function saveFile(file: Blob) {
  const url = URL.createObjectURL(file);
  const link = document.createElement("a");
  link.href = url;
  link.download = FILE_NAME;
  document.body.append(link);
  link.click();
  link.remove();
  // Some browsers read the file only after the click has been handled.
  window.setTimeout(() => URL.revokeObjectURL(url), 60_000);
}
