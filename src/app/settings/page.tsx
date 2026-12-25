"use client";

import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { AppHeader } from "@/app/_components/app-header";
import { DownloadDataButton } from "@/app/_components/download-data-button";
import { LoadingPage } from "@/app/_components/loading-page";
import { SessionUnavailable } from "@/app/_components/session-unavailable";
import { useAuthSession } from "@/app/_hooks/use-auth-session";
import { AccountSections } from "./_components/account-sections";
import { DeleteAccountSection } from "./_components/delete-account-section";
import { DevicesSection } from "./_components/devices-section";
import { SettingsSection } from "./_components/settings-section";

export default function SettingsPage() {
  const router = useRouter();
  const { endSessionOn401, message, refresh, signOut, status, user } =
    useAuthSession();

  useEffect(() => {
    if (status === "signed-out") {
      router.replace("/");
    }
  }, [router, status]);

  async function handleLogout() {
    if (await signOut()) {
      router.replace("/");
    }
  }

  if (!user) {
    return status === "unavailable" ? (
      <SessionUnavailable
        message={message ?? "Authentication is unavailable."}
        onRetry={() => void refresh()}
      />
    ) : (
      <LoadingPage message="Opening your settings..." />
    );
  }

  return (
    <main className="app-shell">
      <div className="app-container flex max-w-3xl flex-col gap-5 sm:gap-6">
        <AppHeader
          authBusy={status === "loading"}
          onLogout={() => void handleLogout()}
          user={user}
        />

        <div className="pt-1">
          <p className="section-eyebrow">Your account</p>
          <h1 className="page-title mt-2">Settings</h1>
        </div>

        {message ? (
          <div className="status-error" role="status">
            {message}
          </div>
        ) : null}

        <AccountSections endSessionOn401={endSessionOn401} />
        <DevicesSection endSessionOn401={endSessionOn401} />
        <SettingsSection
          description="Get a JSON file with your account, corrections, quiz answers, and sign-in records."
          id="download-title"
          title="Download your data"
        >
          <DownloadDataButton endSessionOn401={endSessionOn401} />
        </SettingsSection>
        <DeleteAccountSection />
      </div>
    </main>
  );
}
