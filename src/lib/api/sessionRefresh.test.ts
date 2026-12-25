import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { z } from "zod";

const OkSchema = z.object({ ok: z.boolean() });
const REFRESH = "/api/auth/refresh";

type Handler = (init: RequestInit) => Response | Promise<Response>;

const cookies = { cookie: "" };
const calls: { path: string; init: RequestInit }[] = [];
let handlers: Record<string, Handler>;
let client: typeof import("./client");
let session: typeof import("./sessionRefresh");

function sent(path: string) {
  return calls.filter((call) => call.path === path);
}

function csrfOf(call: { init: RequestInit }) {
  return new Headers(call.init.headers).get("X-XSRF-TOKEN");
}

function apiError(status: number, code: string) {
  return Response.json(
    { error: { code, message: `Message for ${code}.` } },
    { status },
  );
}

const unauthorized = () => apiError(401, "unauthorized");
const noContent = () => new Response(null, { status: 204 });
const ok = () => Response.json({ ok: true });

// Fails with 401 until the refresh endpoint has succeeded once.
function backendWithExpiredAccess() {
  let renewed = false;
  handlers[REFRESH] = () => {
    renewed = true;
    return noContent();
  };
  return () => (renewed ? ok() : unauthorized());
}

function hangUntilAborted(init: RequestInit) {
  return new Promise<Response>((_resolve, reject) => {
    init.signal?.addEventListener("abort", () => reject(init.signal?.reason));
  });
}

beforeEach(async () => {
  vi.useFakeTimers();
  vi.resetModules();
  calls.length = 0;
  cookies.cookie = "XSRF-TOKEN=first";
  handlers = {};
  vi.stubGlobal("document", cookies);
  vi.stubGlobal("navigator", {});
  vi.stubGlobal("fetch", async (path: string, init: RequestInit = {}) => {
    calls.push({ path, init });
    // Yield so concurrent callers overlap like real requests.
    await Promise.resolve();
    return handlers[path](init);
  });
  client = await import("./client");
  session = await import("./sessionRefresh");
});

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe("retrying a request after 401", () => {
  it("refreshes once and resends the same request with the current CSRF token", async () => {
    const respond = backendWithExpiredAccess();
    const refresh = handlers[REFRESH];
    handlers[REFRESH] = (init) => {
      cookies.cookie = "XSRF-TOKEN=second";
      return refresh(init);
    };
    handlers["/api/v1/corrections"] = respond;

    await expect(
      client.fetchJson("/api/v1/corrections", OkSchema, {
        method: "POST",
        body: '{"text":"안녕"}',
      }),
    ).resolves.toEqual({ ok: true });

    const [first, second, ...rest] = sent("/api/v1/corrections");
    expect(rest).toEqual([]);
    expect(second.init).toMatchObject({
      method: "POST",
      body: '{"text":"안녕"}',
    });
    expect(csrfOf(first)).toBe("first");
    expect(csrfOf(second)).toBe("second");
    expect(sent(REFRESH)).toHaveLength(1);
    expect(sent(REFRESH)[0].init).toMatchObject({
      method: "POST",
      keepalive: true,
    });
    expect(csrfOf(sent(REFRESH)[0])).toBe("first");
  });

  it("resends an uploaded image", async () => {
    handlers["/api/v1/ocr/extract"] = backendWithExpiredAccess();
    const body = new FormData();
    body.set("image", new File(["pixels"], "note.png", { type: "image/png" }));

    await client.fetchJson("/api/v1/ocr/extract", OkSchema, {
      method: "POST",
      body,
    });

    const uploads = sent("/api/v1/ocr/extract");
    expect(uploads).toHaveLength(2);
    for (const upload of uploads) {
      expect(new Headers(upload.init.headers).has("Content-Type")).toBe(false);
      // Encode each send like the browser does; a consumed body would throw.
      const form = await new Response(upload.init.body).formData();
      expect(await (form.get("image") as File).text()).toBe("pixels");
    }
  });

  it("stops after one resend when the backend keeps answering 401", async () => {
    handlers[REFRESH] = noContent;
    handlers["/api/v1/auth/me"] = unauthorized;

    await expect(
      client.fetchJson("/api/v1/auth/me", OkSchema),
    ).rejects.toMatchObject({ status: 401, code: "unauthorized" });
    expect(sent("/api/v1/auth/me")).toHaveLength(2);
    expect(sent(REFRESH)).toHaveLength(1);
  });

  it("shares one refresh between concurrent 401 responses", async () => {
    const respond = backendWithExpiredAccess();
    const paths = Array.from({ length: 8 }, (_, index) => `/api/v1/r${index}`);
    for (const path of paths) handlers[path] = respond;

    await Promise.all(paths.map((path) => client.fetchJson(path, OkSchema)));

    expect(sent(REFRESH)).toHaveLength(1);
    for (const path of paths) expect(sent(path)).toHaveLength(2);
  });

  it("does not refresh again for a 401 that arrives after the refresh", async () => {
    const respond = backendWithExpiredAccess();
    handlers["/api/v1/fast"] = respond;
    let answerSlow!: () => void;
    let slowCalls = 0;
    handlers["/api/v1/slow"] = () => {
      slowCalls += 1;
      return slowCalls === 1
        ? new Promise((resolve) => {
            answerSlow = () => resolve(unauthorized());
          })
        : ok();
    };

    const slow = client.fetchJson("/api/v1/slow", OkSchema);
    await client.fetchJson("/api/v1/fast", OkSchema);
    answerSlow();

    await expect(slow).resolves.toEqual({ ok: true });
    expect(sent(REFRESH)).toHaveLength(1);
  });

  it("refreshes again when a later request expires", async () => {
    handlers["/api/v1/first"] = backendWithExpiredAccess();
    await client.fetchJson("/api/v1/first", OkSchema);
    handlers["/api/v1/later"] = backendWithExpiredAccess();
    await client.fetchJson("/api/v1/later", OkSchema);
    expect(sent(REFRESH)).toHaveLength(2);
  });

  it.each([400, 403, 429, 500, 502, 503, 504])(
    "neither refreshes nor resends on status %i",
    async (status) => {
      handlers["/api/v1/corrections"] = () => apiError(status, "some_error");
      await expect(
        client.fetchJson("/api/v1/corrections", OkSchema, {
          method: "POST",
          body: "{}",
        }),
      ).rejects.toMatchObject({ status, code: "some_error" });
      expect(calls).toHaveLength(1);
    },
  );

  it("neither refreshes nor resends on a network error", async () => {
    handlers["/api/v1/corrections"] = () => {
      throw new TypeError("Failed to fetch");
    };
    await expect(
      client.fetchJson("/api/v1/corrections", OkSchema, { method: "POST" }),
    ).rejects.toThrow(TypeError);
    expect(calls).toHaveLength(1);
  });

  it("does not refresh for auth endpoints", async () => {
    handlers["/api/auth/logout"] = unauthorized;
    await expect(
      client.fetchNoContent("/api/auth/logout", { method: "POST" }),
    ).rejects.toMatchObject({ status: 401 });
    expect(calls).toHaveLength(1);
  });

  // The current backend answers the unknown refresh path with one of these.
  it.each([
    ["an expired session (401)", unauthorized],
    ["a live session (404)", () => new Response("{}", { status: 404 })],
  ])(
    "keeps the original error without resending when the old backend reports %s",
    async (_name, refresh) => {
      handlers[REFRESH] = refresh;
      handlers["/api/v1/corrections"] = unauthorized;

      await expect(
        client.fetchJson("/api/v1/corrections", OkSchema, {
          method: "POST",
          body: "{}",
        }),
      ).rejects.toMatchObject({
        status: 401,
        code: "unauthorized",
        message: "Message for unauthorized.",
      });
      expect(sent("/api/v1/corrections")).toHaveLength(1);
      expect(sent(REFRESH)).toHaveLength(1);
    },
  );

  it("asks for a new sign-in when the session was revoked", async () => {
    handlers[REFRESH] = () => apiError(401, "session_revoked");
    handlers["/api/v1/auth/me"] = unauthorized;
    await expect(
      client.fetchJson("/api/v1/auth/me", OkSchema),
    ).rejects.toMatchObject({
      status: 401,
      code: "session_revoked",
      message: "For your security, please sign in again.",
    });
    expect(sent("/api/v1/auth/me")).toHaveLength(1);
  });

  it("reports a failed refresh as unavailable, not signed out", async () => {
    handlers[REFRESH] = () => apiError(503, "auth_unavailable");
    handlers["/api/v1/auth/me"] = unauthorized;
    await expect(
      client.fetchJson("/api/v1/auth/me", OkSchema),
    ).rejects.toMatchObject({ status: 503, code: "auth_unavailable" });
    expect(sent(REFRESH)).toHaveLength(1);
    expect(sent("/api/v1/auth/me")).toHaveLength(1);
  });
});

describe("refresh request", () => {
  it.each([
    [204, "renewed"],
    [200, "unavailable"],
    [401, "signed-out"],
    [404, "signed-out"],
    [403, "unavailable"],
    [429, "unavailable"],
    [503, "unavailable"],
  ])("maps status %i to %s with a single request", async (status, outcome) => {
    handlers[REFRESH] = () => new Response(null, { status });
    await expect(session.refreshSession()).resolves.toBe(outcome);
    expect(sent(REFRESH)).toHaveLength(1);
  });

  it("retries once after 403 when a new CSRF token was issued", async () => {
    cookies.cookie = "";
    handlers[REFRESH] = (init) => {
      if (csrfOf({ init }) === "issued") return noContent();
      cookies.cookie = "XSRF-TOKEN=issued";
      return apiError(403, "forbidden");
    };
    await expect(session.refreshSession()).resolves.toBe("renewed");
    expect(sent(REFRESH).map(csrfOf)).toEqual([null, "issued"]);
  });

  it("stops after one CSRF retry even if every 403 issues another token", async () => {
    let issued = 0;
    handlers[REFRESH] = () => {
      issued += 1;
      cookies.cookie = `XSRF-TOKEN=token-${issued}`;
      return apiError(403, "forbidden");
    };
    await expect(session.refreshSession()).resolves.toBe("unavailable");
    expect(sent(REFRESH)).toHaveLength(2);
  });

  it("retries a network error once after half a second", async () => {
    let attempts = 0;
    handlers[REFRESH] = () => {
      attempts += 1;
      if (attempts === 1) throw new TypeError("Failed to fetch");
      return noContent();
    };
    const outcome = session.refreshSession();
    await vi.advanceTimersByTimeAsync(499);
    expect(sent(REFRESH)).toHaveLength(1);
    await vi.advanceTimersByTimeAsync(1);
    await expect(outcome).resolves.toBe("renewed");
    expect(sent(REFRESH)).toHaveLength(2);
  });

  it.each([
    ["500 then 204", [500, 204], "renewed"],
    ["502 then 204", [502, 204], "renewed"],
    ["504 then 204", [504, 204], "renewed"],
    ["500 twice", [500, 500], "unavailable"],
    ["502 twice", [502, 502], "unavailable"],
    ["a network error then 502", ["network", 502], "unavailable"],
    ["502 then a network error", [502, "network"], "unavailable"],
    ["502 then 503", [502, 503], "unavailable"],
    ["502 then 401", [502, 401], "signed-out"],
  ] as const)(
    "shares one retry between lost responses: %s",
    async (_name, answers, outcome) => {
      let next = 0;
      handlers[REFRESH] = () => {
        // Past the scripted answers a further retry would succeed and be caught.
        const answer = answers[next++] ?? 204;
        if (answer === "network") throw new TypeError("Failed to fetch");
        return new Response(null, { status: answer });
      };
      const result = session.refreshSession();
      await vi.advanceTimersByTimeAsync(499);
      expect(sent(REFRESH)).toHaveLength(1);
      await vi.advanceTimersByTimeAsync(5_000);
      await expect(result).resolves.toBe(outcome);
      expect(sent(REFRESH)).toHaveLength(2);
    },
  );

  it("gives up within the 10 second grace period when nothing answers", async () => {
    handlers[REFRESH] = hangUntilAborted;
    const settled = vi.fn();
    void session.refreshSession().then(settled);
    await vi.advanceTimersByTimeAsync(8_499);
    expect(settled).not.toHaveBeenCalled();
    await vi.advanceTimersByTimeAsync(1);
    expect(settled).toHaveBeenCalledWith("unavailable");
    expect(sent(REFRESH)).toHaveLength(2);
  });

  it("can refresh again after a failure", async () => {
    handlers[REFRESH] = () => new Response(null, { status: 503 });
    await expect(session.refreshSession()).resolves.toBe("unavailable");
    handlers[REFRESH] = noContent;
    await expect(session.refreshSession()).resolves.toBe("renewed");
  });
});

describe("cross-tab lock", () => {
  // Grants one holder at a time and honours the wait signal, like Web Locks.
  function stubLocks() {
    let tail: Promise<unknown> = Promise.resolve();
    const request = vi.fn(
      (
        _name: string,
        { signal }: { signal: AbortSignal },
        task: () => Promise<unknown>,
      ) => {
        const previous = tail;
        const result = new Promise((resolve, reject) => {
          const abort = () => reject(signal.reason);
          signal.addEventListener("abort", abort);
          void previous.then(() => {
            if (signal.aborted) return;
            signal.removeEventListener("abort", abort);
            task().then(resolve, reject);
          });
        });
        tail = result.catch(() => undefined);
        return result;
      },
    );
    vi.stubGlobal("navigator", { locks: { request } });
    return request;
  }

  it("waits for another holder before refreshing", async () => {
    const request = stubLocks();
    handlers[REFRESH] = noContent;
    let release!: () => void;
    const holder = session.withAuthLock(
      () => new Promise<void>((resolve) => (release = resolve)),
    );
    const outcome = session.refreshSession();
    await vi.advanceTimersByTimeAsync(1_000);
    expect(sent(REFRESH)).toHaveLength(0);

    release();
    await holder;
    await expect(outcome).resolves.toBe("renewed");
    expect(sent(REFRESH)).toHaveLength(1);
    expect(request).toHaveBeenCalledWith(
      "cherryk-auth",
      expect.anything(),
      expect.any(Function),
    );
  });

  it("refreshes without the lock after waiting five seconds", async () => {
    stubLocks();
    handlers[REFRESH] = noContent;
    void session.withAuthLock(() => new Promise(() => undefined));
    const outcome = session.refreshSession();
    await vi.advanceTimersByTimeAsync(4_999);
    expect(sent(REFRESH)).toHaveLength(0);
    await vi.advanceTimersByTimeAsync(1);
    await expect(outcome).resolves.toBe("renewed");
    expect(sent(REFRESH)).toHaveLength(1);
  });

  it("does not cut off or repeat a slow task that already holds the lock", async () => {
    stubLocks();
    const task = vi.fn(
      () => new Promise<string>((done) => setTimeout(() => done("done"), 6000)),
    );
    const result = session.withAuthLock(task);
    await vi.advanceTimersByTimeAsync(6_000);
    await expect(result).resolves.toBe("done");
    expect(task).toHaveBeenCalledOnce();
  });

  it("propagates a task failure without running the task again", async () => {
    stubLocks();
    const task = vi.fn(async () => {
      throw new Error("logout failed");
    });
    await expect(session.withAuthLock(task)).rejects.toThrow("logout failed");
    expect(task).toHaveBeenCalledOnce();
  });

  it.each([
    ["Web Locks are missing", {}],
    [
      "Web Locks reject",
      { locks: { request: () => Promise.reject(new Error("SecurityError")) } },
    ],
  ])("still refreshes when %s", async (_name, navigator) => {
    vi.stubGlobal("navigator", navigator);
    handlers[REFRESH] = noContent;
    await expect(session.refreshSession()).resolves.toBe("renewed");
    expect(sent(REFRESH)).toHaveLength(1);
  });
});
