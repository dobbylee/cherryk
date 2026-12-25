import { useEffect, useRef, type FormEvent, type ReactNode } from "react";
import type { AccountDeletion } from "@/app/_hooks/use-account-deletion";

/** The last step before deletion. Children hold what the person must confirm. */
export function AccountDeletionForm({
  accountName,
  cancelLabel,
  canDelete = true,
  children,
  deletion,
  onCancel,
}: {
  accountName: string;
  cancelLabel: string;
  canDelete?: boolean;
  children?: ReactNode;
  deletion: AccountDeletion;
  onCancel: () => void;
}) {
  const { checkAgain, isBusy, message, requestDeletion, status } = deletion;
  // Until the result is known, asking again could only confuse the answer.
  const mustCheck = status === "unclear" || status === "checking";
  const checkButtonRef = useRef<HTMLButtonElement | null>(null);
  const messageRef = useRef<HTMLParagraphElement | null>(null);

  useEffect(() => {
    // The button that had the focus is gone or was disabled meanwhile.
    if (status === "unclear") {
      checkButtonRef.current?.focus();
    } else if (message) {
      messageRef.current?.focus();
    }
  }, [message, status]);

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (isBusy) {
      return;
    }
    if (mustCheck) {
      void checkAgain();
    } else if (canDelete) {
      void requestDeletion();
    }
  }

  return (
    <form className="grid gap-4" onSubmit={handleSubmit}>
      {mustCheck ? null : (
        <>
          <p className="text-sm leading-6 break-words">
            Account to delete: <strong>{accountName}</strong>
          </p>
          {children}
        </>
      )}
      <div>
        <div aria-live="polite">
          {message ? (
            <p
              className={`mb-4 ${
                status === "unclear" ? "status-neutral" : "status-error"
              }`}
              ref={messageRef}
              tabIndex={-1}
            >
              {message}
            </p>
          ) : null}
          {isBusy ? (
            <p className="status-neutral mb-4">
              {status === "deleting"
                ? "Deleting your account. Please keep this page open..."
                : "Checking your account..."}
            </p>
          ) : null}
        </div>
        <div className="flex flex-col gap-2 sm:flex-row">
          {mustCheck ? (
            <button
              className="button-primary"
              disabled={isBusy}
              // Without a key, React would turn this button into the cancel one.
              key="check"
              ref={checkButtonRef}
              type="submit"
            >
              Check again
            </button>
          ) : (
            <>
              <button
                className="button-secondary"
                disabled={isBusy}
                onClick={onCancel}
                type="button"
              >
                {cancelLabel}
              </button>
              <button
                className="button-danger"
                disabled={isBusy || !canDelete}
                type="submit"
              >
                Permanently delete my account
              </button>
            </>
          )}
        </div>
      </div>
    </form>
  );
}
