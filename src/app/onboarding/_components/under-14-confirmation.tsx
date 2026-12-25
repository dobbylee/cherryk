import { useEffect, useRef } from "react";
import { AccountDeletionForm } from "@/app/_components/account-deletion-form";
import { useAccountDeletion } from "@/app/_hooks/use-account-deletion";

export function Under14Confirmation({ onBack }: { onBack: () => void }) {
  const deletion = useAccountDeletion();
  const headingRef = useRef<HTMLHeadingElement | null>(null);

  useEffect(() => headingRef.current?.focus(), []);

  return (
    <section aria-labelledby="under-14-title" className="grid gap-4">
      <h2
        className="text-xl font-bold tracking-[-0.025em] outline-none"
        id="under-14-title"
        ref={headingRef}
        tabIndex={-1}
      >
        Are you under 14?
      </h2>
      <AccountDeletionForm
        cancelLabel="No, go back"
        deletion={deletion}
        onCancel={onBack}
      >
        <p className="text-sm leading-6 text-[var(--foreground-soft)]">
          CherryK is for people aged 14 or older. If you are under 14, we have
          to delete your account.
        </p>
        <p className="status-error">
          Deleting removes your account and all of your records, including
          corrections and quiz answers. This can’t be undone.
        </p>
      </AccountDeletionForm>
    </section>
  );
}
