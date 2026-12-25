import type { FormEvent, ReactNode } from "react";
import type { AccountDeletion } from "@/app/_hooks/use-account-deletion";

/** The last step before deletion. Children hold what the person must confirm. */
export function AccountDeletionForm({
  cancelLabel,
  canDelete = true,
  children,
  deletion,
  onCancel,
}: {
  cancelLabel: string;
  canDelete?: boolean;
  children?: ReactNode;
  deletion: AccountDeletion;
  onCancel: () => void;
}) {
  const { checkAgain, isBusy, message, requestDeletion, status } = deletion;
  // Until the result is known, asking again could only confuse the answer.
  const mustCheck = status === "unknown" || status === "checking";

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
      {mustCheck ? null : children}
      <div>
        <div aria-live="polite">
          {message ? (
            <p
              className={
                status === "unknown"
                  ? "status-neutral mb-4"
                  : "status-error mb-4"
              }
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
            <button className="button-primary" disabled={isBusy} type="submit">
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
