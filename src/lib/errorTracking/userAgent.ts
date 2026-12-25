const BROWSERS: [name: string, version: RegExp][] = [
  ["Edge", /\bEdg(?:e|A|iOS)?\/(\d{1,4})/],
  ["Opera", /\bOPR\/(\d{1,4})/],
  ["Samsung Internet", /\bSamsungBrowser\/(\d{1,4})/],
  ["Firefox", /\b(?:Firefox|FxiOS)\/(\d{1,4})/],
  ["Chrome", /\b(?:Chrome|CriOS)\/(\d{1,4})/],
  ["Safari", /\bVersion\/(\d{1,4}(?:\.\d{1,4})?).*\bSafari\//],
];

const SYSTEMS: [name: string, version: RegExp][] = [
  ["iOS", /\b(?:iPhone|iPad|iPod).*? OS (\d{1,4}(?:_\d{1,4})?)/],
  ["Android", /\bAndroid (\d{1,4}(?:\.\d{1,4})?)/],
  ["Windows", /\bWindows NT (\d{1,4}\.\d{1,4})/],
  ["ChromeOS", /\bCrOS \w+ (\d{1,5})/],
  ["macOS", /\bMac OS X (\d{1,4}[_.]\d{1,4})/],
  ["Linux", /\bLinux\b()/],
];

/** Keeps only the browser and OS name and version, never the raw user agent. */
export function describeUserAgent(userAgent: string) {
  return {
    browser: firstMatch(BROWSERS, userAgent),
    os: firstMatch(SYSTEMS, userAgent),
  };
}

function firstMatch(patterns: [string, RegExp][], userAgent: string) {
  for (const [name, pattern] of patterns) {
    const version = pattern.exec(userAgent)?.[1];
    if (version !== undefined) {
      return { name, version: version.replace("_", ".") || undefined };
    }
  }
  return undefined;
}
