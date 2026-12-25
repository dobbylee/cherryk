import { ApiRequestError } from "@/lib/api/client";

/** The level comes from a fixed list, so a 400 can only mean the time zone. */
export function describeSettingsError(error: unknown) {
  return error instanceof ApiRequestError && error.status === 400
    ? "We can’t use that time zone. Choose another city that shares your local time."
    : "We couldn’t confirm that your settings were saved. Please try again.";
}
