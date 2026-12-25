import type { NextConfig } from "next";
import { withErrorTracking } from "./src/lib/errorTracking/buildConfig";
import { normalizeSpringBackendOrigin } from "./src/lib/springBackendOrigin";

const STANDALONE_OUTPUT = "standalone";

export function createNextConfig(
  configuredSpringBackendOrigin: string | undefined,
  configuredOutput?: string,
): NextConfig {
  const springBackendOrigin = normalizeSpringBackendOrigin(
    configuredSpringBackendOrigin,
  );
  if (!springBackendOrigin) {
    throw new Error(
      "SPRING_BACKEND_ORIGIN is required because CherryK uses Spring for all API and authentication routes.",
    );
  }

  // Vercel builds leave NEXT_OUTPUT unset; only the portable container build
  // opts into a standalone server bundle.
  const output = configuredOutput?.trim();
  if (output && output !== STANDALONE_OUTPUT) {
    throw new Error(`NEXT_OUTPUT must be "${STANDALONE_OUTPUT}" or unset.`);
  }

  return {
    ...(output ? { output: STANDALONE_OUTPUT } : {}),
    typedRoutes: true,
    async rewrites() {
      return {
        beforeFiles: [
          {
            source: "/api/v1/:path*",
            destination: `${springBackendOrigin}/api/v1/:path*`,
          },
          {
            source: "/api/auth/:path*",
            destination: `${springBackendOrigin}/api/auth/:path*`,
          },
        ],
        afterFiles: [],
        fallback: [],
      };
    },
  };
}

const nextConfig = () =>
  withErrorTracking(
    createNextConfig(
      process.env.SPRING_BACKEND_ORIGIN,
      process.env.NEXT_OUTPUT,
    ),
    process.env,
  );

export default nextConfig;
