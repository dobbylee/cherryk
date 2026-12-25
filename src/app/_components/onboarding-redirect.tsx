"use client";

import { useRouter } from "next/navigation";
import { useEffect } from "react";
import { onOnboardingRequired } from "@/lib/api/onboardingRequired";

/** Moves an open page to onboarding when an API starts to require it. */
export function OnboardingRedirect() {
  const router = useRouter();
  useEffect(
    () => onOnboardingRequired(() => router.replace("/onboarding")),
    [router],
  );
  return null;
}
