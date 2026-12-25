import { DownloadDataButton } from "@/app/_components/download-data-button";
import { LogoMark } from "@/app/_components/icons";
import { SessionMessage } from "@/app/_components/session-message";
import { useAccountDeletion } from "@/app/_hooks/use-account-deletion";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import type { AuthUser } from "@/lib/contracts/auth";
import { useOnboarding } from "../_hooks/use-onboarding";
import { CancelSection } from "./cancel-section";
import { DeletionConfirmation } from "./deletion-confirmation";
import { OnboardingForm } from "./onboarding-form";

/** Mount with the user id as key: no answer may carry over to another account. */
export function OnboardingContent({
  onLogout,
  session,
  user,
}: {
  onLogout: () => void;
  session: AuthSession;
  user: AuthUser;
}) {
  const { endSessionOn401, message, messageTone, refresh, status } = session;
  const onboarding = useOnboarding(user, session);
  const { deletionReason, returnedFrom, returnToForm } = onboarding;
  const deletion = useAccountDeletion(user.id, refresh);
  const isBusy = status === "loading" || onboarding.isSaving;

  return (
    <main className="app-shell">
      <div className="app-container flex max-w-3xl flex-col gap-5 sm:gap-6">
        {/* The other pages stay closed until this one is done, so no links. */}
        <header className="flex items-center justify-between gap-3 border-b border-[var(--line)] pb-4 sm:min-h-14">
          <span className="inline-flex items-center gap-0.5">
            <LogoMark className="h-9 w-9 shrink-0" />
            <span className="brand-wordmark text-[var(--foreground)]">
              Cherry<span className="text-[var(--brand-cherry)]">K</span>
            </span>
          </span>
          <button
            className="button-quiet"
            disabled={isBusy || deletion.mustStay}
            onClick={onLogout}
            type="button"
          >
            Log out
          </button>
        </header>

        <div className="pt-1">
          <p className="section-eyebrow">Account setup</p>
          <h1 className="page-title mt-2">
            Welcome, {user.displayName || "Learner"}
          </h1>
          <div className="page-description mt-3 max-w-2xl">
            <p>
              Tell us a little about yourself. New accounts that don’t finish
              this step are deleted after about a day.
            </p>
            <p>
              Had an account before this step was added? We’ll keep it. Our
              Terms of Service and Privacy Notice have changed since then.
            </p>
          </div>
        </div>

        {message ? (
          <SessionMessage message={message} tone={messageTone} />
        ) : null}

        <div className="surface-card-elevated p-5 sm:p-8">
          {deletionReason ? (
            <DeletionConfirmation
              // The email is only available after onboarding.
              accountName={user.displayName || "Unnamed account"}
              deletion={deletion}
              onBack={() => {
                deletion.clearMessage();
                returnToForm();
              }}
              reason={deletionReason}
            />
          ) : (
            <OnboardingForm isBusy={isBusy} onboarding={onboarding} />
          )}
        </div>

        <section
          aria-labelledby="onboarding-data-title"
          className="surface-card grid gap-3 p-5 sm:p-6"
        >
          <div>
            <h2 className="text-sm font-bold" id="onboarding-data-title">
              Your data
            </h2>
            <p className="mt-1 text-sm leading-6 text-[var(--muted)]">
              Get a copy of your account, learning, and sign-in records at any
              time.
            </p>
          </div>
          <DownloadDataButton endSessionOn401={endSessionOn401} />
        </section>

        {deletionReason ? null : (
          <CancelSection
            disabled={isBusy}
            focusOnMount={returnedFrom === "cancel"}
            onCancel={onboarding.cancelOnboarding}
          />
        )}
      </div>
    </main>
  );
}
