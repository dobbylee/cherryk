"use client";

import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { LoadingPage } from "@/app/_components/loading-page";
import { SessionUnavailable } from "@/app/_components/session-unavailable";
import { useAuthSession } from "@/app/_hooks/use-auth-session";
import { SettingsContent } from "./_components/settings-content";

export default function SettingsPage() {
  const router = useRouter();
  const session = useAuthSession();
  const { message, refresh, signOut, status, user } = session;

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
    <SettingsContent
      key={user.id}
      onLogout={() => void handleLogout()}
      session={session}
      user={user}
    />
  );
}
