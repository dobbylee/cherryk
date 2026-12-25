import { startBrowserErrorTracking } from "./browser";

// next.config.ts adds this module only when the DSN is set.
const dsn = process.env.NEXT_PUBLIC_SENTRY_DSN;

if (dsn) {
  startBrowserErrorTracking({
    dsn,
    release: process.env.CHERRYK_RELEASE || undefined,
    environment: process.env.CHERRYK_ENVIRONMENT || "local",
  });
}
