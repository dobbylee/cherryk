import {
  createStackParser,
  createTransport,
  Scope,
  type BaseTransportOptions,
  type Transport,
} from "@sentry/core";
import { nodeStackLineParser, ServerRuntimeClient } from "@sentry/core/server";
import {
  createSendPolicy,
  sharedClientOptions,
  type ErrorTrackingOptions,
} from "./clientOptions";
import { keepAliveUntil } from "./requestLifetime";
import { toReportedRoute } from "./routes";
import { buildSafeEvent, type FrameLocation } from "./safeEvent";

const FLUSH_TIMEOUT_MS = 2_000;
const PROXY_ROUTE = "/proxy";
const BUILD_OUTPUT_PATH = /(?:^|\/)\.next\/(server\/[\w./~[\]-]+)$/;
const DEPENDENCY_PATH = /.*\/node_modules\/([\w./~@+-]+)$/;
const NODE_INTERNAL = /^node:[\w/]+$/;

/** Reports uncaught errors from server rendering and the proxy. */
export function createServerErrorReporter(
  { dsn, release, environment }: ErrorTrackingOptions,
  makeTransport: (
    options: BaseTransportOptions,
  ) => Transport = makeServerTransport,
) {
  const policy = createSendPolicy((event, originalException) =>
    buildSafeEvent(event, originalException, {
      platform: "node",
      release,
      environment,
      route:
        event.transaction === PROXY_ROUTE
          ? PROXY_ROUTE
          : toReportedRoute(event.transaction ?? ""),
      locateFrame: locateServerFrame,
    }),
  );

  const client = new ServerRuntimeClient({
    ...sharedClientOptions,
    dsn,
    release,
    environment,
    integrations: [],
    stackParser: createStackParser(nodeStackLineParser()),
    traceLifecycle: "static",
    transport: policy.guardTransport(makeTransport),
    beforeSend: policy.beforeSend,
  });
  client.init();

  return async (error: unknown, routePath: string) => {
    // A scope of its own: nothing global can attach request data to the event.
    const scope = new Scope();
    scope.setTransactionName(routePath);
    client.captureException(error, { originalException: error }, scope);
    // Next.js does not wait for this function when rendering fails, and a
    // serverless host can freeze the process right after the response.
    const delivery = Promise.resolve(client.flush(FLUSH_TIMEOUT_MS));
    keepAliveUntil(delivery);
    await delivery;
  };
}

function makeServerTransport(options: BaseTransportOptions) {
  return createTransport(options, async ({ body }) => {
    const response = await fetch(options.url, {
      method: "POST",
      body: body as BodyInit,
      headers: options.headers,
      signal: AbortSignal.timeout(FLUSH_TIMEOUT_MS),
    });
    return {
      statusCode: response.status,
      headers: {
        "x-sentry-rate-limits": response.headers.get("X-Sentry-Rate-Limits"),
        "retry-after": response.headers.get("Retry-After"),
      },
    };
  });
}

/** Removes the deployment directory, which can name a machine or a user. */
function locateServerFrame(filename: string): FrameLocation | null {
  const buildPath = BUILD_OUTPUT_PATH.exec(filename)?.[1];
  if (buildPath) {
    return { filename: `app:///.next/${buildPath}`, inApp: true };
  }
  const dependencyPath = DEPENDENCY_PATH.exec(filename)?.[1];
  if (dependencyPath) {
    return { filename: `node_modules/${dependencyPath}`, inApp: false };
  }
  return NODE_INTERNAL.test(filename) ? { filename, inApp: false } : null;
}
