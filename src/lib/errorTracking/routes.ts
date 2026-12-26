/**
 * Page routes that may appear in error reports. A raw path can carry an id or
 * user text, so any other path is reported as unknown. routes.test.ts keeps
 * the list equal to the pages in src/app.
 */
export const PAGE_ROUTES = [
  "/",
  "/admin/quizzes",
  "/correction",
  "/onboarding",
  "/privacy",
  "/progress",
  "/quizzes",
  "/settings",
  "/terms",
];

export const UNKNOWN_ROUTE = "/(unknown)";

export function toReportedRoute(path: string) {
  const route = path.length > 1 ? path.replace(/\/$/, "") : path;
  return PAGE_ROUTES.includes(route) ? route : UNKNOWN_ROUTE;
}
