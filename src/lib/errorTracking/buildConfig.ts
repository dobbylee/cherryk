import type { NextConfig } from "next";
import { uploadAndRemoveSourceMaps } from "./sourceMaps";

type BuildEnvironment = Readonly<Record<string, string | undefined>>;

/**
 * Adds error tracking to the build. The DSN always becomes a build constant, so
 * a build without one drops the SDK from every bundle, and a DSN that is set
 * only at runtime cannot turn on a part of it.
 */
export function withErrorTracking(
  config: NextConfig,
  environment: BuildEnvironment,
): NextConfig {
  const dsn = environment.NEXT_PUBLIC_SENTRY_DSN?.trim() ?? "";
  const env = { ...config.env, NEXT_PUBLIC_SENTRY_DSN: dsn };
  if (!dsn) return { ...config, env };

  const uploadsSourceMaps = Boolean(
    environment.SENTRY_AUTH_TOKEN &&
    environment.SENTRY_ORG &&
    environment.SENTRY_PROJECT,
  );
  const release =
    environment.VERCEL_GIT_COMMIT_SHA || environment.SENTRY_RELEASE || "";

  return {
    ...config,
    env: {
      ...env,
      CHERRYK_RELEASE: release,
      CHERRYK_ENVIRONMENT:
        environment.VERCEL_ENV || environment.SENTRY_ENVIRONMENT || "local",
    },
    instrumentationInject: ["./src/lib/errorTracking/inject.server.ts"],
    instrumentationClientInject: ["./src/lib/errorTracking/inject.client.ts"],
    ...(uploadsSourceMaps
      ? {
          productionBrowserSourceMaps: true,
          turbopack: { ...config.turbopack, debugIds: true },
          compiler: {
            ...config.compiler,
            runAfterProductionCompile: (directories) =>
              uploadAndRemoveSourceMaps({ ...directories, release }),
          },
        }
      : {}),
  };
}
