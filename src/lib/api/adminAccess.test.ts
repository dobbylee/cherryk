import { afterEach, describe, expect, it, vi } from "vitest";
vi.mock("server-only", () => ({}));
import { AdminAuthError, requireAdminAccount } from "./adminAccess";

const request = new Request("http://localhost/admin/quizzes");

function requestWithCookies(cookie: string) {
  return new Request("https://cherryk.kr/admin/quizzes", {
    headers: { cookie },
  });
}

describe("Spring admin access helper", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("accepts access allowed by Spring", async () => {
    const resolveSpringAccess = vi.fn(async () => "allowed" as const);

    await expect(
      requireAdminAccount(
        request,
        "https://api.example.test",
        resolveSpringAccess,
      ),
    ).resolves.toBeUndefined();
    expect(resolveSpringAccess).toHaveBeenCalledWith(
      "https://api.example.test",
      request.headers,
    );
  });

  it("forwards only the Spring session cookie", async () => {
    const fetchMock = vi.fn<typeof fetch>(
      async () => new Response(null, { status: 204 }),
    );
    vi.stubGlobal("fetch", fetchMock);
    const springRequest = new Request(
      "https://preview.cherryk.kr/admin/quizzes",
      {
        headers: {
          cookie:
            "vercel_protection=private; CHERRYK_SESSION=spring-session; other=value",
        },
      },
    );

    await expect(
      requireAdminAccount(springRequest, "https://api.example.test"),
    ).resolves.toBeUndefined();

    expect(fetchMock).toHaveBeenCalledOnce();
    const [url, init] = fetchMock.mock.calls[0];
    expect(url.toString()).toBe("https://api.example.test/api/v1/admin/access");
    expect(init).toMatchObject({
      cache: "no-store",
      headers: { cookie: "CHERRYK_SESSION=spring-session" },
      redirect: "manual",
    });
  });

  it("forwards the access and session cookies together", async () => {
    const fetchMock = vi.fn<typeof fetch>(
      async () => new Response(null, { status: 204 }),
    );
    vi.stubGlobal("fetch", fetchMock);

    await requireAdminAccount(
      requestWithCookies(
        "CHERRYK_SESSION=old; other=value; CHERRYK_ACCESS=token; XSRF-TOKEN=csrf",
      ),
      "https://api.example.test",
    );

    expect(fetchMock.mock.calls[0][1]?.headers).toEqual({
      cookie: "CHERRYK_ACCESS=token; CHERRYK_SESSION=old",
    });
  });

  it.each([
    ["no auth cookie", "XSRF-TOKEN=csrf", "unauthorized"],
    ["only an old session cookie", "CHERRYK_SESSION=old", "unauthorized"],
    ["an access cookie", "CHERRYK_ACCESS=token", "session_expired"],
  ])("classifies 401 with %s", async (_name, cookies, code) => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => new Response(null, { status: 401 })),
    );

    await expect(
      requireAdminAccount(
        requestWithCookies(cookies),
        "https://api.example.test",
      ),
    ).rejects.toMatchObject({ code });
  });

  it.each([
    ["onboarding_required", "onboarding_required"],
    ["forbidden", "forbidden"],
    [undefined, "forbidden"],
  ])("classifies 403 with body code %s", async (bodyCode, code) => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () =>
        bodyCode
          ? Response.json(
              { error: { code: bodyCode, message: "Denied." } },
              { status: 403 },
            )
          : new Response("denied", { status: 403 }),
      ),
    );

    await expect(
      requireAdminAccount(request, "https://api.example.test"),
    ).rejects.toMatchObject({ code });
  });

  it("does not report an unavailable backend as signed out", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => new Response(null, { status: 503 })),
    );

    const error = await requireAdminAccount(
      requestWithCookies("CHERRYK_ACCESS=token"),
      "https://api.example.test",
    ).catch((caught) => caught);
    expect(error).toBeInstanceOf(Error);
    expect(error).not.toBeInstanceOf(AdminAuthError);
  });

  it("rejects missing or invalid Spring origins before forwarding cookies", async () => {
    const fetchMock = vi.fn<typeof fetch>();
    vi.stubGlobal("fetch", fetchMock);

    await expect(requireAdminAccount(request, undefined)).rejects.toThrow(
      "SPRING_BACKEND_ORIGIN is required",
    );
    await expect(
      requireAdminAccount(request, "https://api.example.test/unexpected-path"),
    ).rejects.toThrow(
      "SPRING_BACKEND_ORIGIN must be an HTTPS origin without credentials, path, query, or fragment.",
    );
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it.each([
    ["unauthorized", "unauthorized", "Authentication required."],
    ["forbidden", "forbidden", "Admin access is not allowed."],
  ] as const)(
    "maps Spring %s access to the %s layout error",
    async (springAccess, code, message) => {
      await expect(
        requireAdminAccount(
          request,
          "https://api.example.test",
          async () => springAccess,
        ),
      ).rejects.toMatchObject({ code, message });
    },
  );
});
