import Link from "next/link";
import { useEffect, useRef, useState } from "react";
import { AccountDeletionForm } from "@/app/_components/account-deletion-form";
import type { AccountDeletion } from "@/app/_hooks/use-account-deletion";
import { PageSection } from "@/app/_components/page-section";

const CONFIRMATION = "DELETE";

export function DeleteAccountSection({
  accountName,
  deletion,
  isDownloading,
}: {
  accountName: string;
  deletion: AccountDeletion;
  isDownloading: boolean;
}) {
  const [isConfirming, setIsConfirming] = useState(false);
  const [typed, setTyped] = useState("");
  const openButtonRef = useRef<HTMLButtonElement | null>(null);
  const inputRef = useRef<HTMLInputElement | null>(null);
  const wasConfirming = useRef(false);

  useEffect(() => {
    if (isConfirming) {
      inputRef.current?.focus();
    } else if (wasConfirming.current) {
      openButtonRef.current?.focus();
    }
    wasConfirming.current = isConfirming;
  }, [isConfirming]);

  function handleCancel() {
    setTyped("");
    deletion.clearMessage();
    setIsConfirming(false);
  }

  return (
    <PageSection
      description={
        <>
          Deletes your account and all of your records, including corrections
          and quiz answers. This can’t be undone. See our{" "}
          <Link className="text-link" href="/privacy">
            Privacy Notice
          </Link>
          .
        </>
      }
      id="delete-title"
      title="Delete account"
    >
      {isConfirming ? (
        <AccountDeletionForm
          accountName={accountName}
          canDelete={typed.trim() === CONFIRMATION && !isDownloading}
          cancelLabel="Keep my account"
          deletion={deletion}
          onCancel={handleCancel}
        >
          <div>
            <label
              className="block text-sm font-bold"
              htmlFor="delete-confirmation"
            >
              Type {CONFIRMATION} to confirm
            </label>
            <input
              autoCapitalize="characters"
              autoComplete="off"
              className="form-control mt-2 min-h-11 px-3 text-base sm:max-w-sm"
              disabled={deletion.isBusy}
              id="delete-confirmation"
              onChange={(event) => setTyped(event.target.value)}
              ref={inputRef}
              spellCheck={false}
              type="text"
              value={typed}
            />
          </div>
        </AccountDeletionForm>
      ) : (
        <button
          className="button-danger w-full sm:w-fit"
          onClick={() => setIsConfirming(true)}
          ref={openButtonRef}
          type="button"
        >
          Delete my account
        </button>
      )}
    </PageSection>
  );
}
