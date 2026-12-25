import { AppHeader } from "@/app/_components/app-header";
import { DownloadDataButton } from "@/app/_components/download-data-button";
import { SessionMessage } from "@/app/_components/session-message";
import { useAccountDeletion } from "@/app/_hooks/use-account-deletion";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import type { AuthUser } from "@/lib/contracts/auth";
import { useAccountSettings } from "../_hooks/use-account-settings";
import { AccountSections } from "./account-sections";
import { DeleteAccountSection } from "./delete-account-section";
import { DevicesSection } from "./devices-section";
import { SettingsSection } from "./settings-section";

/** Mount with the user id as key: nothing here may carry over to another account. */
export function SettingsContent({
  onLogout,
  session,
  user,
}: {
  onLogout: () => void;
  session: AuthSession;
  user: AuthUser;
}) {
  const { endSessionOn401, message, messageTone, refresh, status } = session;
  const settings = useAccountSettings(user.id, session);
  const deletion = useAccountDeletion(user.id, refresh);

  return (
    <main className="app-shell">
      <div className="app-container flex max-w-3xl flex-col gap-5 sm:gap-6">
        <AppHeader
          authBusy={status === "loading" || deletion.mustStay}
          onLogout={onLogout}
          user={user}
        />

        <div className="pt-1">
          <p className="section-eyebrow">Your account</p>
          <h1 className="page-title mt-2">Settings</h1>
        </div>

        {message ? (
          <SessionMessage message={message} tone={messageTone} />
        ) : null}

        <AccountSections settings={settings} />
        <DevicesSection endSessionOn401={endSessionOn401} />
        <SettingsSection
          description="Get a JSON file with your account, corrections, quiz answers, and sign-in records."
          id="download-title"
          title="Download your data"
        >
          <DownloadDataButton endSessionOn401={endSessionOn401} />
        </SettingsSection>
        <DeleteAccountSection
          accountName={
            settings.account?.email ?? user.displayName ?? "Unnamed account"
          }
          deletion={deletion}
        />
      </div>
    </main>
  );
}
