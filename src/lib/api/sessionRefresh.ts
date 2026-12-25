import { readCsrfToken } from "./csrfToken";

export type RefreshOutcome =
  "renewed" | "signed-out" | "revoked" | "unavailable";

const AUTH_LOCK = "cherryk-auth";
const LOCK_WAIT_MS = 5_000;
// The server accepts the previous refresh token for 10 seconds after it was
// used, so a lost response must be retried well within that window.
const REFRESH_TIMEOUT_MS = 4_000;
const NETWORK_RETRY_DELAY_MS = 500;

let inFlight: Promise<RefreshOutcome> | null = null;
let settledCount = 0;
let lastOutcome: RefreshOutcome = "unavailable";

// Take a checkpoint before sending a request and pass it to refreshSession when
// that request gets a 401. If a refresh finished in between, its outcome already
// answers for the request and no second refresh is sent.
export function refreshCheckpoint() {
  return settledCount;
}

export function refreshSession(
  checkpoint = settledCount,
): Promise<RefreshOutcome> {
  if (settledCount > checkpoint) {
    return Promise.resolve(lastOutcome);
  }

  inFlight ??= withAuthLock(requestRefresh)
    .catch((): RefreshOutcome => "unavailable")
    .then((outcome) => {
      lastOutcome = outcome;
      settledCount += 1;
      inFlight = null;
      return outcome;
    });
  return inFlight;
}

// Serializes cookie-changing auth requests across tabs. The lock only avoids
// needless rotations, so a stalled holder or a missing API must not block auth.
// It is not reentrant: never refresh or log out from inside the task.
export async function withAuthLock<T>(task: () => Promise<T>): Promise<T> {
  const locks = typeof navigator === "undefined" ? undefined : navigator.locks;
  if (!locks) {
    return task();
  }

  const waiting = new AbortController();
  const timer = setTimeout(() => waiting.abort(), LOCK_WAIT_MS);
  let started = false;
  try {
    return await locks.request(AUTH_LOCK, { signal: waiting.signal }, () => {
      started = true;
      clearTimeout(timer);
      return task();
    });
  } catch (error) {
    if (started) {
      throw error;
    }
  } finally {
    clearTimeout(timer);
  }
  return task();
}

async function requestRefresh(): Promise<RefreshOutcome> {
  let networkRetried = false;
  let csrfRetried = false;

  for (;;) {
    const csrfToken = readCsrfToken();
    const result = await sendRefresh(csrfToken).catch(() => null);
    if (result === null || isLostResponse(result.status)) {
      if (networkRetried) {
        return "unavailable";
      }
      networkRetried = true;
      await delay(NETWORK_RETRY_DELAY_MS);
      continue;
    }

    if (result.status === 204) {
      return "renewed";
    }
    if (result.status === 401) {
      return result.code === "session_revoked" ? "revoked" : "signed-out";
    }
    // A backend without the refresh endpoint has no refreshable session.
    if (result.status === 404) {
      return "signed-out";
    }
    // The CSRF cookie ends with the browser session; the 403 issues a new one.
    const issuedToken = readCsrfToken();
    if (
      result.status === 403 &&
      !csrfRetried &&
      issuedToken &&
      issuedToken !== csrfToken
    ) {
      csrfRetried = true;
      continue;
    }
    return "unavailable";
  }
}

// A proxy can answer 5xx after the backend already rotated the token, so treat it
// like a lost response. The backend itself answers 503 when it did not refresh.
function isLostResponse(status: number) {
  return status >= 500 && status !== 503;
}

async function sendRefresh(csrfToken: string | null) {
  const timeout = new AbortController();
  const timer = setTimeout(() => timeout.abort(), REFRESH_TIMEOUT_MS);
  try {
    const response = await fetch("/api/auth/refresh", {
      method: "POST",
      cache: "no-store",
      headers: csrfToken ? { "X-XSRF-TOKEN": csrfToken } : undefined,
      // Lets the new cookies arrive even if the page is navigating away.
      keepalive: true,
      signal: timeout.signal,
    });
    return {
      status: response.status,
      code: response.status === 401 ? await readErrorCode(response) : undefined,
    };
  } finally {
    clearTimeout(timer);
  }
}

async function readErrorCode(response: Response): Promise<string | undefined> {
  try {
    const payload = (await response.json()) as {
      error?: { code?: unknown };
    } | null;
    const code = payload?.error?.code;
    return typeof code === "string" ? code : undefined;
  } catch {
    return undefined;
  }
}

function delay(milliseconds: number) {
  return new Promise<void>((resolve) => setTimeout(resolve, milliseconds));
}
