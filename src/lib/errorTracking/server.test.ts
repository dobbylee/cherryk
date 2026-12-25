import { getGlobalScope } from "@sentry/core";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  DSN,
  findSecrets,
  parseEnvelope,
  resetSdkState,
  SECRET_MESSAGE,
  SECRETS,
} from "./testSupport";

const DEPLOYMENT = `/home/${SECRETS.token}/app`;

const request = {
  path: `/admin/quizzes?q=${SECRETS.query}`,
  method: "POST",
  headers: { cookie: SECRETS.cookie, authorization: SECRETS.token },
};

const context = {
  routerKind: "App Router",
  routePath: "/admin/quizzes",
  routeType: "render",
  revalidateReason: undefined,
} as const;

const REQUEST_CONTEXTS = [
  Symbol.for("@next/request-context"),
  Symbol.for("@vercel/request-context"),
];

const fetchSpy = vi.fn<typeof fetch>(async () => new Response("{}"));

beforeEach(() => {
  vi.stubGlobal("fetch", fetchSpy);
});

afterEach(() => {
  for (const name of REQUEST_CONTEXTS) Reflect.deleteProperty(globalThis, name);
  vi.unstubAllEnvs();
  vi.unstubAllGlobals();
  fetchSpy.mockReset();
  fetchSpy.mockImplementation(async () => new Response("{}"));
  resetSdkState();
});

describe("server error tracking", () => {
  it("sends only allowlisted fields of a request error", async () => {
    const { onRequestError } = await loadServerModule(DSN);
    getGlobalScope().setUser({ email: SECRETS.email });
    getGlobalScope().setExtra("body", SECRETS.body);
    const error = Object.assign(new TypeError(SECRET_MESSAGE), {
      requestBody: SECRETS.body,
    });
    error.stack = [
      `TypeError: ${SECRET_MESSAGE}`,
      `    at render (${DEPLOYMENT}/.next/server/chunks/ssr/[root-of-the-server]__0a._.js:1:20)`,
      `    at ${SECRETS.sentence} (${DEPLOYMENT}/.next/server/app/page.js:1:10)`,
      `    at run (${DEPLOYMENT}/node_modules/next/dist/server.js:2:3)`,
      `    at node:internal/process/task_queues:105:5`,
      `    at other (${DEPLOYMENT}/${SECRETS.query}.js:9:9)`,
    ].join("\n");

    await onRequestError(error, request, context);

    expect(fetchSpy).toHaveBeenCalledTimes(1);
    const [url, init] = fetchSpy.mock.calls[0]!;
    expect(findSecrets(`${String(url)}${JSON.stringify(init)}`)).toEqual([]);
    const body = String(init?.body);
    expect(findSecrets(body)).toEqual([]);
    const [headers, itemHeaders, event] = parseEnvelope(body);
    expect(Object.keys(headers).sort()).toEqual(["event_id", "sent_at"]);
    expect(itemHeaders).toEqual({ type: "event" });
    expect(event).toEqual({
      event_id: headers.event_id,
      timestamp: expect.any(Number),
      platform: "node",
      sdk: {
        name: "sentry.javascript.node",
        version: expect.any(String),
        settings: { infer_ip: "never" },
      },
      level: "error",
      release: "abc123",
      environment: "production",
      transaction: "/admin/quizzes",
      exception: {
        values: [
          {
            type: "TypeError",
            stacktrace: {
              frames: [
                {
                  filename: "node:internal/process/task_queues",
                  in_app: false,
                  lineno: 105,
                  colno: 5,
                },
                {
                  filename: "node_modules/next/dist/server.js",
                  in_app: false,
                  function: "run",
                  lineno: 2,
                  colno: 3,
                },
                {
                  filename: "app:///.next/server/app/page.js",
                  in_app: true,
                  lineno: 1,
                  colno: 10,
                },
                {
                  filename:
                    "app:///.next/server/chunks/ssr/[root-of-the-server]__0a._.js",
                  in_app: true,
                  function: "render",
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

  it("keeps only the code of a failed backend request", async () => {
    const { onRequestError } = await loadServerModule(DSN);
    const cause = Object.assign(new Error(SECRET_MESSAGE), {
      code: "ECONNREFUSED",
    });
    await onRequestError(
      new TypeError("fetch failed", { cause }),
      request,
      context,
    );

    const body = String(fetchSpy.mock.calls[0]![1]?.body);
    expect(parseEnvelope(body)[2].exception.values[0].value).toBe(
      "ECONNREFUSED",
    );
    expect(findSecrets(body)).toEqual([]);
  });

  it("drops the content of a thrown object and of an unknown route", async () => {
    const { reportServerError } = await loadServerModule(DSN);
    await reportServerError({ ...SECRETS }, `/share/${SECRETS.token}`);

    const body = String(fetchSpy.mock.calls[0]![1]?.body);
    expect(findSecrets(body)).toEqual([]);
    expect(parseEnvelope(body)[2].transaction).toBe("/(unknown)");
  });

  it("reports one error once when both the proxy and Next.js report it", async () => {
    const { onRequestError, reportServerError } = await loadServerModule(DSN);
    const error = new Error(SECRET_MESSAGE);
    await reportServerError(error, "/proxy");
    await onRequestError(error, request, context);

    expect(fetchSpy).toHaveBeenCalledTimes(1);
    const body = String(fetchSpy.mock.calls[0]![1]?.body);
    expect(parseEnvelope(body)[2].transaction).toBe("/proxy");
  });

  it.each(REQUEST_CONTEXTS)(
    "keeps the function alive through %s until the report is sent",
    async (name) => {
      let finishRequest = () => {};
      fetchSpy.mockImplementation(
        () =>
          new Promise((resolve) => {
            finishRequest = () => resolve(new Response("{}"));
          }),
      );
      const waitUntil = vi.fn<(promise: Promise<unknown>) => void>();
      Object.assign(globalThis, { [name]: { get: () => ({ waitUntil }) } });
      const { onRequestError } = await loadServerModule(DSN);

      // Next.js drops this promise when rendering fails.
      void onRequestError(new Error(SECRET_MESSAGE), request, context);

      expect(waitUntil).toHaveBeenCalledOnce();
      let settled = false;
      const kept = waitUntil.mock.calls[0]![0].then(() => (settled = true));
      await vi.waitFor(() => expect(fetchSpy).toHaveBeenCalledOnce());
      expect(settled).toBe(false);
      finishRequest();
      await kept;
    },
  );

  it.each([
    ["is empty", () => undefined],
    ["has no waitUntil", () => ({})],
    [
      "throws",
      () => ({
        waitUntil: () => {
          throw new Error("no request");
        },
      }),
    ],
  ])("still reports when the request context %s", async (_name, get) => {
    Object.assign(globalThis, { [REQUEST_CONTEXTS[1]!]: { get } });
    const { onRequestError } = await loadServerModule(DSN);

    await expect(
      onRequestError(new Error(SECRET_MESSAGE), request, context),
    ).resolves.toBeUndefined();
    expect(fetchSpy).toHaveBeenCalledOnce();
  });

  it("does not fail the request when Sentry is unreachable", async () => {
    fetchSpy.mockRejectedValue(new Error("offline"));
    const { onRequestError } = await loadServerModule(DSN);

    await expect(
      onRequestError(new Error(SECRET_MESSAGE), request, context),
    ).resolves.toBeUndefined();
  });

  it.each([undefined, ""])("sends nothing with the DSN %j", async (dsn) => {
    const { onRequestError } = await loadServerModule(dsn);
    await onRequestError(new Error(SECRET_MESSAGE), request, context);

    expect(fetchSpy).not.toHaveBeenCalled();
  });
});

async function loadServerModule(dsn: string | undefined) {
  vi.stubEnv("NEXT_PUBLIC_SENTRY_DSN", dsn);
  vi.stubEnv("CHERRYK_RELEASE", "abc123");
  vi.stubEnv("CHERRYK_ENVIRONMENT", "production");
  vi.resetModules();
  return import("./inject.server");
}
