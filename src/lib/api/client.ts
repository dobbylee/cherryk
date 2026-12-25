import type { ZodType } from "zod";
import { readCsrfToken } from "./csrfToken";
import { reportOnboardingRequired } from "./onboardingRequired";
import { refreshCheckpoint, refreshSession } from "./sessionRefresh";

// A 401 can resend the request, so the body must be readable more than once.
type ApiRequestInit = Omit<RequestInit, "body"> & { body?: string | FormData };

export class ApiRequestError extends Error {
  constructor(
    message: string,
    readonly status: number,
    readonly code?: string,
  ) {
    super(message);
    this.name = "ApiRequestError";
  }
}

export class ApiContractError extends Error {
  constructor() {
    super("Response did not match the expected API contract.");
    this.name = "ApiContractError";
  }
}

export async function fetchJson<TResponse>(
  path: string,
  schema: ZodType<TResponse>,
  init?: ApiRequestInit,
): Promise<TResponse> {
  const response = await sendRequest(path, init);
  const payload = await readJsonBody(response);

  if (!response.ok) {
    throw toRequestError(response, payload);
  }

  const result = schema.safeParse(payload);
  if (!result.success) {
    throw new ApiContractError();
  }
  return result.data;
}

export async function fetchNoContent(
  path: string,
  init?: ApiRequestInit,
): Promise<void> {
  const response = await sendRequest(path, init);
  if (response.ok) {
    return;
  }

  throw toRequestError(response, await readJsonBody(response));
}

export async function fetchBlob(
  path: string,
  init?: ApiRequestInit,
): Promise<Blob> {
  const response = await sendRequest(path, init);
  if (!response.ok) {
    throw toRequestError(response, await readJsonBody(response));
  }
  return response.blob();
}

function toRequestError(response: Response, payload: unknown) {
  const apiError = readApiError(payload);
  if (response.status === 403 && apiError?.code === "onboarding_required") {
    reportOnboardingRequired();
  }
  return new ApiRequestError(
    apiError?.message ?? `Request failed with status ${response.status}`,
    response.status,
    apiError?.code,
  );
}

// The backend rejects with 401 before running a request, so sending it once more
// after a successful refresh cannot repeat work or usage charges. The exception is
// an account deleted while the request ran: its session is gone, so it cannot be
// refreshed and nothing is sent again, unless someone signed in again in the same
// browser meanwhile. Then the request runs once more, for that account.
async function sendRequest(
  path: string,
  init?: ApiRequestInit,
): Promise<Response> {
  const checkpoint = refreshCheckpoint();
  const response = await fetch(path, prepareRequest(init));
  // Auth endpoints do not use the access token; refreshing cannot help them.
  if (response.status !== 401 || path.startsWith("/api/auth/")) {
    return response;
  }

  switch (await refreshSession(checkpoint)) {
    case "renewed":
      return fetch(path, prepareRequest(init));
    case "signed-out":
      return response;
    case "revoked":
      throw new ApiRequestError(
        "For your security, please sign in again.",
        401,
        "session_revoked",
      );
    case "unavailable":
      throw new ApiRequestError(
        "We couldn't confirm your sign-in. Please try again.",
        503,
        "auth_unavailable",
      );
  }
}

function prepareRequest(init?: ApiRequestInit): RequestInit {
  const headers = new Headers(init?.headers);
  const hasFormDataBody =
    typeof FormData !== "undefined" && init?.body instanceof FormData;

  if (init?.body && !hasFormDataBody && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json");
  }

  const method = (init?.method ?? "GET").toUpperCase();
  if (
    !["GET", "HEAD", "OPTIONS", "TRACE"].includes(method) &&
    !headers.has("X-XSRF-TOKEN")
  ) {
    const csrfToken = readCsrfToken();
    if (csrfToken) {
      headers.set("X-XSRF-TOKEN", csrfToken);
    }
  }

  return {
    ...init,
    headers,
  };
}

async function readJsonBody(response: Response): Promise<unknown> {
  const body = await response.text();
  if (!body) {
    return undefined;
  }

  try {
    return JSON.parse(body) as unknown;
  } catch {
    return undefined;
  }
}

function readApiError(payload: unknown) {
  if (typeof payload === "object" && payload !== null && "error" in payload) {
    const error = payload.error;
    if (
      typeof error === "object" &&
      error !== null &&
      "message" in error &&
      typeof error.message === "string"
    ) {
      return {
        code:
          "code" in error && typeof error.code === "string"
            ? error.code
            : undefined,
        message: error.message,
      };
    }
  }

  return null;
}
