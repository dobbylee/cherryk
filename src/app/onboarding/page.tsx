"use client";

import { DownloadDataButton } from "@/app/_components/download-data-button";
import { LogoMark } from "@/app/_components/icons";
import { LoadingPage } from "@/app/_components/loading-page";
import { SessionUnavailable } from "@/app/_components/session-unavailable";
import { CancelSection } from "./_components/cancel-section";
import { DeletionConfirmation } from "./_components/deletion-confirmation";
import { OnboardingForm } from "./_components/onboarding-form";
import { useOnboarding } from "./_hooks/use-onboarding";

export default function OnboardingPage() {
  const onboarding = useOnboarding();
  const {
    cancelOnboarding,
    deletionReason,
    endSessionOn401,
    handleLogout,
    isSaving,
    message,
    onboardingUser,
    refresh,
    returnedFrom,
    returnToForm,
    status,
  } = onboarding;

  if (!onboardingUser) {
    return status === "unavailable" ? (
      <SessionUnavailable
        message={message ?? "Authentication is unavailable."}
        onRetry={() => void refresh()}
      />
    ) : (
      <LoadingPage message="Preparing your account..." />
    );
  }

  const isBusy = status === "loading" || isSaving;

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
            disabled={isBusy}
            onClick={() => void handleLogout()}
            type="button"
          >
            Log out
          </button>
        </header>

        <div className="pt-1">
          <p className="section-eyebrow">Account setup</p>
          <h1 className="page-title mt-2">
            Welcome, {onboardingUser.displayName || "Learner"}
          </h1>
          <p className="page-description mt-3 max-w-2xl">
            Tell us a little about yourself. New accounts that don’t finish this
            step are deleted after about a day.
          </p>
        </div>

        {message ? (
          <div className="status-error" role="status">
            {message}
          </div>
        ) : null}

        <div className="surface-card-elevated p-5 sm:p-8">
          {deletionReason ? (
            <DeletionConfirmation
              onBack={returnToForm}
              reason={deletionReason}
            />
          ) : (
            <OnboardingForm onboarding={onboarding} />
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
            onCancel={cancelOnboarding}
          />
        )}
      </div>
    </main>
  );
}
