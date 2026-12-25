import { deleteAccount } from "@/lib/api/account";
import { fetchCurrentUser } from "@/lib/api/auth";
import { ApiRequestError } from "@/lib/api/client";
import { resolveAuthSession } from "@/lib/authSession";

export type AccountDeletionOutcome =
  | "deleted"
  // The answer was lost, but the sign-in no longer works.
  | "probably-deleted"
  | "signed-out"
  | "not-deleted"
  | "unknown";

export async function requestAccountDeletion(): Promise<AccountDeletionOutcome> {
  try {
    await deleteAccount();
    return "deleted";
  } catch (error) {
    if (error instanceof ApiRequestError && error.status < 500) {
      return error.status === 401 ? "signed-out" : "not-deleted";
    }
    // The server may have deleted the account before the answer failed.
    return checkAccountDeletion();
  }
}

/** Finds out what an unclear answer meant, without asking for deletion again. */
export async function checkAccountDeletion(): Promise<AccountDeletionOutcome> {
  const session = await resolveAuthSession(fetchCurrentUser);
  switch (session.status) {
    case "authenticated":
    case "onboarding-required":
      return "not-deleted";
    case "signed-out":
      return "probably-deleted";
    case "unavailable":
      return "unknown";
  }
}
