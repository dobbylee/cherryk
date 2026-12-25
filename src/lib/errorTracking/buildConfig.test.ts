import type { NextConfig } from "next";
import { describe, expect, it } from "vitest";
import { withErrorTracking } from "./buildConfig";

const config: NextConfig = { typedRoutes: true };
const DSN = { NEXT_PUBLIC_SENTRY_DSN: "https://public@errors.example.test/1" };
const UPLOAD = {
  SENTRY_AUTH_TOKEN: "upload-secret",
  SENTRY_ORG: "org",
  SENTRY_PROJECT: "project",
};

describe("withErrorTracking", () => {
  it.each([
    [UPLOAD],
    [{ NEXT_PUBLIC_SENTRY_DSN: "" }],
    [{ NEXT_PUBLIC_SENTRY_DSN: " " }],
  ])(
    "only fixes the DSN as empty when the environment is %j",
    (environment) => {
      expect(withErrorTracking(config, environment)).toEqual({
        ...config,
        env: { NEXT_PUBLIC_SENTRY_DSN: "" },
      });
    },
  );

  it("adds the SDK but no source maps without a complete upload setup", () => {
    const tracked = withErrorTracking(config, {
      ...DSN,
      ...UPLOAD,
      SENTRY_PROJECT: "",
    });

    expect(tracked.typedRoutes).toBe(true);
    expect(tracked.instrumentationInject).toHaveLength(1);
    expect(tracked.instrumentationClientInject).toHaveLength(1);
    expect(tracked).not.toHaveProperty("productionBrowserSourceMaps");
    expect(tracked).not.toHaveProperty("compiler");
  });

  it("never exposes the upload token to the bundles", () => {
    const tracked = withErrorTracking(config, { ...DSN, ...UPLOAD });

    expect(tracked.productionBrowserSourceMaps).toBe(true);
    expect(tracked.compiler?.runAfterProductionCompile).toBeTypeOf("function");
    expect(JSON.stringify(tracked)).not.toContain(UPLOAD.SENTRY_AUTH_TOKEN);
  });

  it("uses the Vercel commit first and variables elsewhere", () => {
    const elsewhere = { SENTRY_RELEASE: "v1", SENTRY_ENVIRONMENT: "staging" };

    expect(withErrorTracking(config, { ...DSN, ...elsewhere }).env).toEqual({
      ...DSN,
      CHERRYK_RELEASE: "v1",
      CHERRYK_ENVIRONMENT: "staging",
    });
    expect(
      withErrorTracking(config, {
        ...DSN,
        ...elsewhere,
        VERCEL_GIT_COMMIT_SHA: "abc123",
        VERCEL_ENV: "production",
      }).env,
    ).toEqual({
      ...DSN,
      CHERRYK_RELEASE: "abc123",
      CHERRYK_ENVIRONMENT: "production",
    });
  });
});
