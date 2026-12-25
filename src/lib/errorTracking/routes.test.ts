import { readdirSync } from "node:fs";
import path from "node:path";
import { describe, expect, it } from "vitest";
import { PAGE_ROUTES, toReportedRoute, UNKNOWN_ROUTE } from "./routes";

describe("reported routes", () => {
  it("lists every page of the app", () => {
    const appDirectory = path.resolve(__dirname, "../../app");
    const pages = readdirSync(appDirectory, { recursive: true })
      .map(String)
      .filter((file) => path.basename(file) === "page.tsx")
      .map((file) => path.posix.join("/", path.dirname(file)));

    expect(pages.sort()).toEqual([...PAGE_ROUTES].sort());
  });

  it("never returns a path that is not listed", () => {
    expect(toReportedRoute("/quizzes/")).toBe("/quizzes");
    expect(toReportedRoute("/quizzes/42")).toBe(UNKNOWN_ROUTE);
    expect(toReportedRoute("")).toBe(UNKNOWN_ROUTE);
  });
});
