import { useState } from "react";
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
  const { message, messageTone, refresh, status } = session;
  const onboarding = useOnboarding(user, session);
  const { deletionReason, returnedFrom, returnToForm } = onboarding;
  const deletion = useAccountDeletion(user.id, refresh);
  // Kept here because a download goes on when someone leaves the confirmation.
  const [isDownloading, setIsDownloading] = useState(false);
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
              isDownloading={isDownloading}
              onDownloadingChange={setIsDownloading}
              onBack={() => {
                deletion.clearMessage();
                returnToForm();
              }}
              reason={deletionReason}
              session={session}
              userId={user.id}
            />
          ) : (
            <OnboardingForm isBusy={isBusy} onboarding={onboarding} />
          )}
        </div>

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
