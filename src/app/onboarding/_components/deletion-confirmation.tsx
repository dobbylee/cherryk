import { useEffect, useRef } from "react";
import { AccountDeletionForm } from "@/app/_components/account-deletion-form";
import { DownloadDataButton } from "@/app/_components/download-data-button";
import type { AccountDeletion } from "@/app/_hooks/use-account-deletion";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import type { DeletionReason } from "../_hooks/use-onboarding";

const reasons: Record<
  DeletionReason,
  { title: string; text: string; cancelLabel: string }
> = {
  "under-14": {
    title: "Are you under 14?",
    text: "CherryK is for people aged 14 or older. If you are under 14, we have to delete your account.",
    cancelLabel: "No, go back",
  },
  cancel: {
    title: "Cancel and delete your account?",
    text: "If you only want to stop for now, go back and log out instead.",
    cancelLabel: "Keep my account",
  },
};

export function DeletionConfirmation({
  accountName,
  deletion,
  isDownloading,
  onBack,
  onDownloadingChange,
  reason,
  session,
  userId,
}: {
  accountName: string;
  deletion: AccountDeletion;
  isDownloading: boolean;
  onBack: () => void;
  onDownloadingChange: (isDownloading: boolean) => void;
  reason: DeletionReason;
  session: AuthSession;
  userId: string;
}) {
  const headingRef = useRef<HTMLHeadingElement | null>(null);
  const { cancelLabel, text, title } = reasons[reason];

  useEffect(() => headingRef.current?.focus(), []);

  return (
    <section aria-labelledby="deletion-title" className="grid gap-4">
      <h2
        className="text-xl font-bold tracking-[-0.025em] outline-none"
        id="deletion-title"
        ref={headingRef}
        tabIndex={-1}
      >
        {title}
      </h2>
      <AccountDeletionForm
        accountName={accountName}
        canDelete={!isDownloading}
        cancelLabel={cancelLabel}
        deletion={deletion}
        onCancel={onBack}
      >
        <p className="text-sm leading-6 text-[var(--foreground-soft)]">
          {text}
        </p>
        <p className="status-error">
          Deleting removes your account and all of your records, including
          corrections and quiz answers. This can’t be undone.
        </p>
        {/* Accounts from before onboarding have records but cannot open Settings yet. */}
        <div className="grid gap-3">
          <p className="text-sm leading-6 text-[var(--foreground-soft)]">
            Want to keep your records? Download a copy before you delete your
            account.
          </p>
          <DownloadDataButton
            disabled={deletion.isBusy || isDownloading}
            onBusyChange={onDownloadingChange}
            session={session}
            userId={userId}
          />
        </div>
      </AccountDeletionForm>
    </section>
  );
}
