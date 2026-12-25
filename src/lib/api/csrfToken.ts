const CSRF_COOKIE = "XSRF-TOKEN";

export function readCsrfToken() {
  if (typeof document === "undefined") {
    return null;
  }

  const prefix = `${CSRF_COOKIE}=`;
  const value = document.cookie
    .split(";")
    .map((cookie) => cookie.trim())
    .find((cookie) => cookie.startsWith(prefix))
    ?.slice(prefix.length);
  if (!value) {
    return null;
  }

  try {
    return decodeURIComponent(value);
  } catch {
    return null;
  }
}
