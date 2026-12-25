// @vitest-environment jsdom
import {
  addBreadcrumb,
  flush,
  getClient,
  getCurrentScope,
  SDK_VERSION,
} from "@sentry/browser";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { startBrowserErrorTracking } from "./browser";
import {
  createRecordingTransport,
  DSN,
  findSecrets,
  parseEnvelope,
  resetSdkState,
  SECRET_MESSAGE,
  SECRETS,
} from "./testSupport";

const CHUNK = "http://localhost:3000/_next/static/chunks/0a-b_c~1.js";
const EXTENSION = "chrome-extension://abcdef/content.js";

let sent: string[];

beforeEach(() => {
  window.history.replaceState(
    null,
    "",
    `/correction?q=${SECRETS.query}#${SECRETS.token}`,
  );
  const recording = createRecordingTransport();
  sent = recording.sent;
  startBrowserErrorTracking(
    { dsn: DSN, release: "abc123", environment: "production" },
    recording.makeTransport,
  );
});

afterEach(() => {
  resetSdkState();
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe("browser error tracking", () => {
  it("sends only allowlisted fields of an uncaught error", async () => {
    vi.spyOn(window.navigator, "userAgent", "get").mockReturnValue(
      `Mozilla/5.0 (iPhone; CPU iPhone OS 26_1 like Mac OS X) Version/26.1 Mobile/15E148 Safari/604.1 ${SECRETS.token}`,
    );
    fillScopeWithSecrets();

    throwUncaught(
      errorAt([
        `onClick (${CHUNK}?dpl=${SECRETS.query}:1:20)`,
        `${SECRETS.sentence} (${CHUNK}:1:10)`,
        `inline (http://localhost:3000/correction?q=${SECRETS.query}:4:2)`,
      ]),
    );
    await flush();

    expect(sent).toHaveLength(1);
    expect(findSecrets(sent[0]!)).toEqual([]);
    const [headers, itemHeaders, event] = parseEnvelope(sent[0]!);
    expect(headers).toEqual({
      event_id: expect.stringMatching(/^[\da-f]{32}$/),
      sent_at: expect.any(String),
    });
    expect(itemHeaders).toEqual({ type: "event" });
    expect(event).toEqual({
      event_id: headers.event_id,
      timestamp: expect.any(Number),
      platform: "javascript",
      sdk: {
        name: "sentry.javascript.browser",
        version: SDK_VERSION,
        integrations: [],
        packages: [{ name: "npm:@sentry/browser", version: SDK_VERSION }],
        settings: { infer_ip: "never" },
      },
      level: "error",
      release: "abc123",
      environment: "production",
      transaction: "/correction",
      contexts: {
        browser: { name: "Safari", version: "26.1" },
        os: { name: "iOS", version: "26.1" },
      },
      exception: {
        values: [
          {
            type: "TypeError",
            stacktrace: {
              frames: [
                {
                  filename: "app:///_next/static/chunks/0a-b_c~1.js",
                  in_app: true,
                  lineno: 1,
                  colno: 10,
                },
                {
                  filename: "app:///_next/static/chunks/0a-b_c~1.js",
                  in_app: true,
                  function: "onClick",
                  lineno: 1,
                  colno: 20,
                },
              ],
            },
          },
        ],
      },
      debug_meta: { images: [] },
    });
  });

  it("reports unhandled rejections without their reason", async () => {
    const error = errorAt([`load (${CHUNK}:1:5)`]);
    error.name = SECRETS.email;
    window.dispatchEvent(
      Object.assign(new Event("unhandledrejection"), { reason: error }),
    );
    await flush();

    expect(sent).toHaveLength(1);
    expect(findSecrets(sent[0]!)).toEqual([]);
    expect(parseEnvelope(sent[0]!)[2].exception.values[0].type).toBe("Error");
  });

  it("keeps only the number of a minified React error", async () => {
    const error = errorAt([`render (${CHUNK}:1:5)`]);
    error.message = `Minified React error #418; visit https://react.dev/errors/418?args[]=${SECRETS.sentence}`;
    throwUncaught(error);
    await flush();

    expect(parseEnvelope(sent[0]!)[2].exception.values[0].value).toBe(
      "Minified React error #418",
    );
    expect(findSecrets(sent[0]!)).toEqual([]);
  });

  it("reports an unknown path without the path itself", async () => {
    window.history.replaceState(null, "", `/share/${SECRETS.token}`);
    throwUncaught(errorAt([`load (${CHUNK}:1:5)`]));
    await flush();

    expect(parseEnvelope(sent[0]!)[2].transaction).toBe("/(unknown)");
    expect(findSecrets(sent[0]!)).toEqual([]);
  });

  it.each([
    ["an extension", [`inject (${EXTENSION}:1:1)`, `run (${CHUNK}:1:5)`]],
    ["an inline script", ["http://localhost:3000/correction:4:2"]],
    ["another origin", ["f (https://cdn.example.test/_next/static/a.js:1:2)"]],
    ["an unknown place", []],
  ])("ignores errors thrown by %s", async (_name, stack) => {
    throwUncaught(errorAt(stack));
    await flush();

    expect(sent).toHaveLength(0);
  });

  it("keeps errors thrown by a native function that own code called", async () => {
    throwUncaught(errorAt(["JSON.parse (<anonymous>)", `load (${CHUNK}:1:5)`]));
    await flush();

    expect(sent).toHaveLength(1);
  });

  it("ignores server errors that the server already reported", async () => {
    const error = errorAt([`render (${CHUNK}:1:5)`]);
    throwUncaught(Object.assign(error, { digest: "123" }));
    await flush();

    expect(sent).toHaveLength(0);
  });

  it("sends a repeated error once and at most five errors an hour", async () => {
    vi.useFakeTimers({ toFake: ["Date"] });
    for (let line = 1; line <= 10; line++) {
      throwUncaught(errorAt([`load (${CHUNK}:${line}:5)`]));
      throwUncaught(errorAt([`load (${CHUNK}:${line}:5)`]));
    }
    await flush();
    expect(sent).toHaveLength(5);

    vi.setSystemTime(Date.now() + 60 * 60 * 1000);
    throwUncaught(errorAt([`load (${CHUNK}:1:5)`]));
    await flush();
    expect(sent).toHaveLength(6);
  });

  it("does not send the SDK's own failure reports", async () => {
    getCurrentScope().addEventProcessor(() => {
      throw new Error(SECRET_MESSAGE);
    });
    getClient()!.captureException(new Error(SECRET_MESSAGE), {
      data: { __sentry__: true },
    });
    throwUncaught(errorAt([`load (${CHUNK}:1:5)`]));
    await flush();

    expect(sent).toEqual([]);
  });

  it("does not send sessions, messages or attachments", async () => {
    const client = getClient()!;
    client.captureMessage(SECRET_MESSAGE);
    client.captureSession({
      ...({} as Parameters<typeof client.captureSession>[0]),
      init: true,
      toJSON: () => ({}) as never,
    });
    getCurrentScope().addAttachment({
      filename: "note.txt",
      data: SECRET_MESSAGE,
    });
    throwUncaught(errorAt([`load (${CHUNK}:1:5)`]));
    await flush();

    expect(sent).toHaveLength(1);
    expect(parseEnvelope(sent[0]!)).toHaveLength(3);
    expect(findSecrets(sent[0]!)).toEqual([]);
  });

  it.each([
    [undefined, 0],
    ["", 0],
    [DSN, 1],
  ])("with the DSN %j sends %i requests", async (dsn, requests) => {
    getCurrentScope().setClient(undefined);
    const fetchSpy = vi.fn(async () => new Response("{}"));
    vi.stubGlobal("fetch", fetchSpy);
    vi.stubEnv("NEXT_PUBLIC_SENTRY_DSN", dsn);
    vi.resetModules();
    await import("./inject.client");
    throwUncaught(errorAt([`load (${CHUNK}:1:5)`]));

    const sdk = await import("@sentry/browser");
    expect(sdk.getClient() !== undefined).toBe(requests > 0);
    await sdk.flush();
    expect(fetchSpy).toHaveBeenCalledTimes(requests);
  });
});

/** The first location is the innermost call, as in a real stack. */
function errorAt(stack: string[]) {
  const error = new TypeError(SECRET_MESSAGE);
  error.stack = [
    `TypeError: ${SECRET_MESSAGE}`,
    ...stack.map((location) => `    at ${location}`),
  ].join("\n");
  return error;
}

function throwUncaught(error: Error) {
  window.dispatchEvent(
    new ErrorEvent("error", {
      error,
      message: `Uncaught ${error.message}`,
      filename: `http://localhost:3000/correction?q=${SECRETS.query}`,
      lineno: 1,
      colno: 1,
      cancelable: true,
    }),
  );
}

function fillScopeWithSecrets() {
  const scope = getCurrentScope();
  scope.setUser({ email: SECRETS.email, ip_address: "203.0.113.9" });
  scope.setTag("sentence", SECRETS.sentence);
  scope.setExtra("body", SECRETS.body);
  scope.setContext("request", { cookie: SECRETS.cookie, q: SECRETS.query });
  scope.setFingerprint([SECRETS.message]);
  scope.setTransactionName(`/correction?q=${SECRETS.query}`);
  addBreadcrumb({ message: SECRET_MESSAGE });
}
