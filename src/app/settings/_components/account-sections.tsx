import type { FormEvent } from "react";
import { LevelField } from "@/app/_components/level-field";
import { TimeZoneField } from "@/app/_components/time-zone-field";
import { formatDate } from "../_lib/format-time";
import type { useAccountSettings } from "../_hooks/use-account-settings";
import {
  SectionError,
  SectionLoading,
  SettingsSection,
} from "./settings-section";

export function AccountSections({
  settings,
}: {
  settings: ReturnType<typeof useAccountSettings>;
}) {
  const { account, change, hasLoadError, isSaving, notice, reload, save } =
    settings;

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    void save();
  }

  if (!account) {
    return (
      <SettingsSection
        description="Your name, level, and time zone."
        id="profile-title"
        title="Profile"
      >
        {hasLoadError ? (
          <SectionError
            message="We couldn’t load your profile."
            onRetry={reload}
          />
        ) : (
          <SectionLoading message="Loading your profile..." />
        )}
      </SettingsSection>
    );
  }

  return (
    <>
      <SettingsSection
        description="Your name and email come from your Google account and update when you sign in."
        id="profile-title"
        title="Profile"
      >
        <dl className="grid gap-4 text-sm sm:grid-cols-3">
          <ProfileItem label="Name" value={account.displayName} />
          <ProfileItem label="Email" value={account.email} />
          <ProfileItem
            label="Learning since"
            value={formatDate(account.createdAt)}
          />
        </dl>
      </SettingsSection>

      <SettingsSection
        description="CherryK explains corrections at your level."
        id="learning-title"
        title="Learning"
      >
        <form className="grid gap-6" onSubmit={handleSubmit}>
          <LevelField
            disabled={isSaving}
            onChange={(level) => change({ level })}
            value={settings.level}
          />
          <TimeZoneField
            disabled={isSaving}
            note="Past learning days stay as they are when you change this."
            onChange={(timeZone) => change({ timeZone })}
            value={settings.timeZone}
          />
          <div>
            <div aria-live="polite">
              {notice ? (
                <p className={`status-${notice.tone} mb-3`}>{notice.text}</p>
              ) : null}
            </div>
            <button
              className="button-primary w-full sm:w-fit"
              disabled={isSaving}
              type="submit"
            >
              {isSaving ? "Saving..." : "Save changes"}
            </button>
          </div>
        </form>
      </SettingsSection>
    </>
  );
}

function ProfileItem({
  label,
  value,
}: {
  label: string;
  value: string | null;
}) {
  return (
    <div className="min-w-0">
      <dt className="text-xs font-semibold text-[var(--muted)]">{label}</dt>
      <dd className="mt-1 font-semibold break-words">{value ?? "Not set"}</dd>
    </div>
  );
}
