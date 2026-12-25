import { deleteAccount } from "@/lib/api/account";
import { fetchCurrentUser } from "@/lib/api/auth";
import { ApiRequestError } from "@/lib/api/client";
import { resolveAuthSession } from "@/lib/authSession";

export type AccountDeletionOutcome =
  | "deleted"
  // The answer was unclear, but the sign-in no longer works.
  | "probably-deleted"
  | "signed-out"
  // Another account is signed in now. Nothing was deleted.
  | "account-changed"
  // Another account is signed in now, after an unclear answer.
  | "account-changed-unclear"
  | "not-deleted"
  // The account still answers, but an unclear request may not have ended yet.
  | "still-there"
  | "unknown";

/** hadUnclearAnswer: an earlier request for this account may have deleted it. */
export async function requestAccountDeletion(
  userId: string,
  hadUnclearAnswer: boolean,
): Promise<AccountDeletionOutcome> {
  try {
    await deleteAccount(userId);
    return "deleted";
  } catch (error) {
    if (!(error instanceof ApiRequestError) || error.status >= 500) {
      // The server may have deleted the account before the answer failed.
      return checkAccountDeletion(userId);
    }
    if (error.status === 401) {
      // A session revoked for security says nothing about the account.
      return hadUnclearAnswer && error.code !== "session_revoked"
        ? "probably-deleted"
        : "signed-out";
    }
    if (hadUnclearAnswer) {
      return checkAccountDeletion(userId);
    }
    return error.code === "account_changed" ? "account-changed" : "not-deleted";
  }
}

/** Finds out what an unclear answer meant, without asking for deletion again. */
export async function checkAccountDeletion(
  userId: string,
): Promise<AccountDeletionOutcome> {
  const session = await resolveAuthSession(fetchCurrentUser);
  switch (session.status) {
    case "authenticated":
    case "onboarding-required":
      return session.user.id === userId
        ? "still-there"
        : "account-changed-unclear";
    case "signed-out":
      // Only a session revoked for security comes with a message.
      return session.message ? "signed-out" : "probably-deleted";
    case "unavailable":
      return "unknown";
  }
}
