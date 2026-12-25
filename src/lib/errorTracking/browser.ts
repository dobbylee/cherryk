import {
  BrowserClient,
  defaultStackParser,
  getCurrentScope,
  globalHandlersIntegration,
  makeFetchTransport,
  type BrowserOptions,
} from "@sentry/browser";
import type { ErrorEvent } from "@sentry/core";
import {
  createSendPolicy,
  sharedClientOptions,
  type ErrorTrackingOptions,
} from "./clientOptions";
import { toReportedRoute } from "./routes";
import { buildSafeEvent, type FrameLocation } from "./safeEvent";
import { describeUserAgent } from "./userAgent";

const BUILD_ASSET_PATH = /^\/_next\/static\/[\w./~-]+$/;
const NATIVE_FRAMES = new Set(["<anonymous>", "[native code]", "native"]);

/** Reports uncaught browser errors that were thrown by CherryK's own chunks. */
export function startBrowserErrorTracking(
  { dsn, release, environment }: ErrorTrackingOptions,
  makeTransport: NonNullable<BrowserOptions["transport"]> = makeFetchTransport,
) {
  const policy = createSendPolicy((event, originalException) => {
    // An error with a digest comes from the server, which already reported it.
    if (hasDigest(originalException) || !isThrownByOwnCode(event)) return null;

    return buildSafeEvent(event, originalException, {
      platform: "javascript",
      release,
      environment,
      route: toReportedRoute(window.location.pathname),
      contexts: describeUserAgent(window.navigator.userAgent),
      locateFrame: locateBrowserFrame,
    });
  });

  const client = new BrowserClient({
    ...sharedClientOptions,
    dsn,
    release,
    environment,
    integrations: [globalHandlersIntegration()],
    stackParser: defaultStackParser,
    transport: policy.guardTransport(makeTransport),
    beforeSend: policy.beforeSend,
  });
  getCurrentScope().setClient(client);
  client.init();
  return client;
}

function locateBrowserFrame(filename: string): FrameLocation | null {
  try {
    const { origin, pathname } = new URL(filename);
    return origin === window.location.origin && BUILD_ASSET_PATH.test(pathname)
      ? { filename: `app://${pathname}`, inApp: true }
      : null;
  } catch {
    return null;
  }
}

/** Drops errors from browser extensions, third-party and injected scripts. */
function isThrownByOwnCode(event: ErrorEvent) {
  const frames = event.exception?.values?.[0]?.stacktrace?.frames ?? [];
  // The last frame is the innermost call.
  const thrownIn = frames
    .flatMap(({ filename }) => filename ?? [])
    .filter((filename) => !NATIVE_FRAMES.has(filename))
    .pop();
  return thrownIn !== undefined && locateBrowserFrame(thrownIn) !== null;
}

function hasDigest(error: unknown) {
  return typeof error === "object" && error !== null && "digest" in error;
}
