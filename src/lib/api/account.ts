import {
  AccountResponseSchema,
  AccountSessionsResponseSchema,
  OnboardingResponseSchema,
  type AccountUpdateRequest,
  type OnboardingRequest,
} from "@/lib/contracts/account";
import type { AccountDeletionRequest } from "@/lib/contracts/account-deletion";
import {
  ApiContractError,
  fetchBlob,
  fetchJson,
  fetchNoContent,
} from "./client";

export function fetchAccount() {
  return fetchJson("/api/v1/account", AccountResponseSchema, {
    cache: "no-store",
  });
}

export function updateAccount(changes: AccountUpdateRequest) {
  return fetchJson("/api/v1/account", AccountResponseSchema, {
    method: "PATCH",
    body: JSON.stringify(changes),
  });
}

export function completeOnboarding(request: OnboardingRequest) {
  return fetchJson("/api/v1/account/onboarding", OnboardingResponseSchema, {
    method: "POST",
    body: JSON.stringify(request),
  });
}

export function fetchAccountSessions() {
  return fetchJson("/api/v1/account/sessions", AccountSessionsResponseSchema, {
    cache: "no-store",
  });
}

export function signOutAccountSession(sessionId: string) {
  return fetchNoContent(
    `/api/v1/account/sessions/${encodeURIComponent(sessionId)}`,
    { method: "DELETE" },
  );
}

export async function exportAccountData() {
  const file = await fetchBlob("/api/v1/account/export", { method: "POST" });
  // The backend breaks the connection off when it fails halfway, but a proxy can
  // pass that on as a complete response. A truncated file is never valid JSON.
  try {
    JSON.parse(await file.text());
  } catch {
    throw new ApiContractError();
  }
  return file;
}

// Do not run this inside withAuthLock: a 401 refreshes the session, which needs
// the same lock.
export function deleteAccount(userId: string) {
  const request: AccountDeletionRequest = { confirmation: "DELETE", userId };
  return fetchNoContent("/api/v1/account/deletion", {
    method: "POST",
    body: JSON.stringify(request),
  });
}
