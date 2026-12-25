import type {
  BaseTransportOptions,
  ErrorEvent,
  EventEnvelope,
  ExhaustiveDataCollection,
  Transport,
} from "@sentry/core";

const WINDOW_MS = 60 * 60 * 1000;
const MAX_EVENTS_PER_WINDOW = 5;

/**
 * Turns off every kind of automatic collection. `satisfies` makes the type
 * check fail when an SDK update adds a new kind.
 */
export const dataCollection = {
  userInfo: false,
  cookies: false,
  httpHeaders: false,
  httpBodies: [],
  urlQueryParams: false,
  graphQL: { document: false, variables: false },
  genAI: { inputs: false, outputs: false },
  mcp: { inputs: false, outputs: false },
  databaseQueryData: false,
  queues: false,
  stackFrameVariables: false,
  frameContextLines: 0,
} satisfies ExhaustiveDataCollection;

export const sharedClientOptions = {
  dataCollection,
  sendClientReports: false,
  maxBreadcrumbs: 0,
  enhanceFetchErrorMessages: false,
} as const;

type MakeTransport<Options extends BaseTransportOptions> = (
  options: Options,
) => Transport;

export type ErrorTrackingOptions = {
  dsn: string;
  release: string | undefined;
  environment: string;
};

/**
 * Connects the allowlist to the client. The SDK reports its own internal
 * failures without calling beforeSend, and those reports can quote the original
 * error, so the transport also refuses everything that beforeSend did not build.
 */
export function createSendPolicy(
  buildEvent: (
    event: ErrorEvent,
    originalException: unknown,
  ) => ErrorEvent | null,
) {
  const builtEvents = new WeakSet<object>();
  const withinBudget = createEventBudget();

  return {
    beforeSend(event: ErrorEvent, hint: { originalException?: unknown }) {
      const safeEvent = buildEvent(event, hint.originalException);
      if (!safeEvent || !withinBudget(safeEvent)) return null;
      builtEvents.add(safeEvent);
      return safeEvent;
    },
    guardTransport<Options extends BaseTransportOptions>(
      makeTransport: MakeTransport<Options>,
    ): MakeTransport<Options> {
      return (options) => {
        const transport = makeTransport(options);
        return {
          flush: (timeout) => transport.flush(timeout),
          send(envelope) {
            const [headers, items] = envelope as EventEnvelope;
            const safeItems = items.filter((item) =>
              builtEvents.has(item[1] as object),
            );
            if (safeItems.length === 0) return Promise.resolve({});
            return transport.send([
              { event_id: headers.event_id, sent_at: headers.sent_at },
              safeItems,
            ] as EventEnvelope);
          },
        };
      };
    },
  };
}

/** Keeps one repeating error from using up the monthly event quota. */
function createEventBudget() {
  let windowStart = 0;
  const seen = new Set<string>();

  return (event: ErrorEvent) => {
    const now = Date.now();
    if (now - windowStart >= WINDOW_MS) {
      windowStart = now;
      seen.clear();
    }

    const signature = JSON.stringify([event.transaction, event.exception]);
    if (seen.has(signature) || seen.size >= MAX_EVENTS_PER_WINDOW) return false;
    seen.add(signature);
    return true;
  };
}
