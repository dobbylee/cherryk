import { useRef } from "react";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { formatDate, formatDateTime } from "../_lib/format-time";
import {
  useSignedInDevices,
  type SignedInDevice,
} from "../_hooks/use-signed-in-devices";
import {
  SectionError,
  SectionLoading,
  SettingsSection,
} from "./settings-section";

export function DevicesSection({
  session,
  userId,
}: {
  session: AuthSession;
  userId: string;
}) {
  const { devices, hasLoadError, notice, reload, signingOutId, signOutDevice } =
    useSignedInDevices(userId, session);
  const headingRef = useRef<HTMLHeadingElement | null>(null);

  async function handleSignOut(device: SignedInDevice) {
    if (await signOutDevice(device)) {
      // The button that had the focus is gone.
      headingRef.current?.focus();
    }
  }

  return (
    <SettingsSection
      description="Sign out a device you no longer use or don’t recognize. It loses access right away."
      headingRef={headingRef}
      id="devices-title"
      title="Signed-in devices"
    >
      <div>
        <div aria-live="polite">
          {notice ? (
            <p className={`status-${notice.tone} mb-4`}>{notice.text}</p>
          ) : null}
        </div>
        {devices ? (
          <>
            <ul className="grid divide-y divide-[var(--line)] rounded-xl border border-[var(--line)]">
              {devices.map((device) => (
                <li
                  className="flex flex-col gap-3 p-4 sm:flex-row sm:items-center sm:justify-between"
                  key={device.id}
                >
                  <div className="min-w-0">
                    <p className="flex flex-wrap items-center gap-2 text-sm font-bold">
                      {device.deviceName}
                      {device.current ? (
                        <span className="rounded-full bg-[var(--accent-soft)] px-2.5 py-0.5 text-xs font-semibold text-[var(--accent-strong)]">
                          This device
                        </span>
                      ) : null}
                    </p>
                    <p
                      className="mt-1 text-xs leading-5 text-[var(--muted)]"
                      id={`device-${device.id}-times`}
                    >
                      Last used {formatDateTime(device.lastUsedAt)} · Signed in{" "}
                      {formatDate(device.createdAt)}
                    </p>
                  </div>
                  {device.current ? null : (
                    <button
                      aria-describedby={`device-${device.id}-times`}
                      aria-label={`Sign out ${device.deviceName}`}
                      className="button-secondary shrink-0"
                      disabled={signingOutId !== null}
                      onClick={() => void handleSignOut(device)}
                      type="button"
                    >
                      {signingOutId === device.id
                        ? "Signing out..."
                        : "Sign out"}
                    </button>
                  )}
                </li>
              ))}
            </ul>
            {devices.some(({ current }) => !current) ? null : (
              <p className="mt-4 text-sm text-[var(--muted)]">
                No other devices are signed in.
              </p>
            )}
          </>
        ) : hasLoadError ? (
          <SectionError
            message="We couldn’t load your devices."
            onRetry={reload}
          />
        ) : (
          <SectionLoading message="Loading your devices..." />
        )}
      </div>
    </SettingsSection>
  );
}
