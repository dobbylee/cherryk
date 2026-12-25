import { describe, expect, it } from "vitest";
import { describeUserAgent } from "./userAgent";

const CHROMIUM = "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/147.0.0.0";

describe("describeUserAgent", () => {
  it.each([
    [
      `Mozilla/5.0 (Windows NT 10.0; Win64; x64) ${CHROMIUM} Safari/537.36 Edg/147.0.0.0`,
      { name: "Edge", version: "147" },
      { name: "Windows", version: "10.0" },
    ],
    [
      `Mozilla/5.0 (Linux; Android 16; SM-S931N) ${CHROMIUM} Mobile Safari/537.36`,
      { name: "Chrome", version: "147" },
      { name: "Android", version: "16" },
    ],
    [
      "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.1 Safari/605.1.15",
      { name: "Safari", version: "26.1" },
      { name: "macOS", version: "10.15" },
    ],
    [
      "Mozilla/5.0 (X11; Linux x86_64; rv:145.0) Gecko/20100101 Firefox/145.0",
      { name: "Firefox", version: "145" },
      { name: "Linux", version: undefined },
    ],
    ["learner@example.com", undefined, undefined],
  ])("describes %s", (userAgent, browser, os) => {
    expect(describeUserAgent(userAgent)).toEqual({ browser, os });
  });
});
