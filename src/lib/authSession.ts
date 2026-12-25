import { ApiRequestError } from "@/lib/api/client";
import type { AuthUser, MeResponse } from "@/lib/contracts/auth";

export type ResolvedAuthSession =
  | { status: "authenticated"; user: AuthUser }
  | { status: "signed-out"; user: null; message: string | null }
  | { status: "unavailable"; user: null; message: string };

export async function resolveAuthSession(
  fetchCurrentUser: () => Promise<MeResponse>,
): Promise<ResolvedAuthSession> {
  try {
    const response = await fetchCurrentUser();
    return response.user
      ? { status: "authenticated", user: response.user }
      : { status: "signed-out", user: null, message: null };
  } catch (error) {
    // The client already tried to refresh, so a remaining 401 is final. Any
    // other failure says nothing about whether the user is signed in.
    if (error instanceof ApiRequestError && error.status === 401) {
      return {
        status: "signed-out",
        user: null,
        message: error.code === "session_revoked" ? error.message : null,
      };
    }
    return {
      status: "unavailable",
      user: null,
      message: "Authentication is unavailable.",
    };
  }
}
