"use client";

import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { LoadingPage } from "@/app/_components/loading-page";
import { SessionUnavailable } from "@/app/_components/session-unavailable";
import { useAuthSession } from "@/app/_hooks/use-auth-session";
import { OnboardingContent } from "./_components/onboarding-content";

export default function OnboardingPage() {
  const router = useRouter();
  const session = useAuthSession();
  const { message, onboardingUser, refresh, signOut, status } = session;

  useEffect(() => {
    if (status === "signed-out" || status === "authenticated") {
      router.replace("/");
    }
  }, [router, status]);

  async function handleLogout() {
    if (await signOut()) {
      router.replace("/");
    }
  }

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

  return (
    <OnboardingContent
      key={onboardingUser.id}
      onLogout={() => void handleLogout()}
      session={session}
      user={onboardingUser}
    />
  );
}
