import { useEffect, useRef } from "react";
import { AccountDeletionForm } from "@/app/_components/account-deletion-form";
import type { AccountDeletion } from "@/app/_hooks/use-account-deletion";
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
  onBack,
  reason,
}: {
  accountName: string;
  deletion: AccountDeletion;
  onBack: () => void;
  reason: DeletionReason;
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
      </AccountDeletionForm>
    </section>
  );
}
