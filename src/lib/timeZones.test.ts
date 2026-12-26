import { afterEach, describe, expect, it, vi } from "vitest";
import {
  browserTimeZone,
  describeLocalTime,
  localDate,
  timeZoneGroups,
} from "./timeZones";

function stubBrowserZone(timeZone: string | undefined) {
  vi.spyOn(Intl, "DateTimeFormat").mockImplementation(
    () =>
      ({
        resolvedOptions: () => ({ timeZone }),
      }) as Intl.DateTimeFormat,
  );
}

const names = (selected: string | null) =>
  timeZoneGroups(selected).flatMap(({ zones }) =>
    zones.map(({ name }) => name),
  );

describe("time zones", () => {
  afterEach(() => vi.restoreAllMocks());

  it.each([
    ["Asia/Calcutta", "Asia/Calcutta"],
    ["Etc/Unknown", null],
    [undefined, null],
  ])("reads the browser zone %s as %s", (zone, expected) => {
    stubBrowserZone(zone);
    expect(browserTimeZone()).toBe(expected);
  });

  it("groups cities by region with the city name first", () => {
    const groups = timeZoneGroups(null);
    const america = groups.find(({ region }) => region === "America");
    expect(america?.zones).toContainEqual({
      name: "America/Indiana/Knox",
      label: "Knox, Indiana",
    });
  });

  it("always offers the selected and the browser zone once", () => {
    vi.spyOn(Intl, "supportedValuesOf").mockReturnValue(["Asia/Calcutta"]);
    stubBrowserZone("UTC");
    expect(names("Asia/Kolkata")).toEqual([
      "Asia/Calcutta",
      "Asia/Kolkata",
      "UTC",
    ]);
    expect(names("Asia/Calcutta")).toEqual(["Asia/Calcutta", "UTC"]);
  });

  it("describes the local time and tolerates an unknown zone", () => {
    const now = new Date("2026-12-25T23:30:00Z");
    expect(describeLocalTime("Europe/Paris", now)).toMatch(
      /^Saturday.*12:30\sAM$/,
    );
    expect(describeLocalTime("Mars/Base", now)).toBeNull();
  });

  it("gives the date in a zone and falls back to the device for an unknown one", () => {
    const now = new Date("2026-12-25T23:30:00Z");
    expect(localDate("Asia/Seoul", now)).toBe("2026-12-26");
    expect(localDate("America/New_York", now)).toBe("2026-12-25");
    const here = now.toLocaleDateString("en-CA");
    expect(localDate("Mars/Base", now)).toBe(here);
    expect(localDate(null, now)).toBe(here);
  });
});
