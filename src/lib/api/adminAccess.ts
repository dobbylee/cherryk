import "server-only";
import { ApiErrorSchema } from "@/lib/contracts/common";
import { normalizeSpringBackendOrigin } from "@/lib/springBackendOrigin";

// The session cookie authenticates against backends that predate access tokens.
const ACCESS_COOKIE = "CHERRYK_ACCESS";
const AUTH_COOKIES = [ACCESS_COOKIE, "CHERRYK_SESSION"];

type SpringAdminAccess =
  "allowed" | "unauthorized" | "forbidden" | "onboarding_required";
type AdminAuthErrorCode =
  Exclude<SpringAdminAccess, "allowed"> | "session_expired";
type SpringAdminAccessResolver = (
  origin: string,
  headers: Headers,
) => Promise<SpringAdminAccess>;

export class AdminAuthError extends Error {
  constructor(
    readonly code: AdminAuthErrorCode,
    message: string,
  ) {
    super(message);
    this.name = "AdminAuthError";
  }
}

export async function requireAdminAccount(
  request: Request,
  springBackendOrigin = process.env.SPRING_BACKEND_ORIGIN,
  resolveSpringAccess: SpringAdminAccessResolver = getSpringAdminAccess,
) {
  const origin = normalizeSpringBackendOrigin(springBackendOrigin);
  if (!origin) {
    throw new Error(
      "SPRING_BACKEND_ORIGIN is required for admin authorization.",
    );
  }

  const access = await resolveSpringAccess(origin, request.headers);
  if (access === "allowed") {
    return;
  }
  if (access === "unauthorized") {
    // Visitors who never signed in have no access cookie and nothing to refresh.
    if (findCookie(request.headers, ACCESS_COOKIE)) {
      throw new AdminAuthError("session_expired", "Session must be refreshed.");
    }
    throw new AdminAuthError("unauthorized", "Authentication required.");
  }
  if (access === "onboarding_required") {
    throw new AdminAuthError(
      "onboarding_required",
      "Account setup must be completed.",
    );
  }
  throw new AdminAuthError("forbidden", "Admin access is not allowed.");
}

async function getSpringAdminAccess(
  origin: string,
  requestHeaders: Headers,
): Promise<SpringAdminAccess> {
  const cookie = AUTH_COOKIES.map((name) => findCookie(requestHeaders, name))
    .filter((value) => value !== undefined)
    .join("; ");
  const response = await fetch(new URL("/api/v1/admin/access", origin), {
    cache: "no-store",
    headers: cookie ? { cookie } : undefined,
    redirect: "manual",
  });

  if (response.status === 204) {
    return "allowed";
  }
  if (response.status === 401) {
    return "unauthorized";
  }
  if (response.status === 403) {
    const error = ApiErrorSchema.safeParse(
      await response.json().catch(() => null),
    );
    return error.success && error.data.error.code === "onboarding_required"
      ? "onboarding_required"
      : "forbidden";
  }
  throw new Error(
    `Spring admin access check failed with status ${response.status}.`,
  );
}

function findCookie(headers: Headers, name: string) {
  const prefix = `${name}=`;
  return headers
    .get("cookie")
    ?.split(";")
    .map((cookie) => cookie.trim())
    .find((cookie) => cookie.startsWith(prefix));
}
