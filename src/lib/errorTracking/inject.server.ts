import type { Instrumentation } from "next";
import { createServerErrorReporter } from "./server";

// next.config.ts and proxy.ts load this module only when the DSN is set.
const dsn = process.env.NEXT_PUBLIC_SENTRY_DSN;

const reportError = dsn
  ? createServerErrorReporter({
      dsn,
      release: process.env.CHERRYK_RELEASE || undefined,
      environment: process.env.CHERRYK_ENVIRONMENT || "local",
    })
  : undefined;

export async function reportServerError(error: unknown, routePath: string) {
  await reportError?.(error, routePath);
}

// The request argument holds the URL, cookies and headers, so it is not used.
export const onRequestError: Instrumentation.onRequestError = (
  error,
  _request,
  { routePath },
) => reportServerError(error, routePath);
