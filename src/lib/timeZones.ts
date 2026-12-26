export type TimeZoneGroup = {
  region: string;
  zones: { name: string; label: string }[];
};

const OTHER_REGION = "Other";

/** Null when the browser cannot tell. Old names are fine: the server renames them. */
export function browserTimeZone(): string | null {
  const name = Intl.DateTimeFormat().resolvedOptions().timeZone;
  return name && name !== "Etc/Unknown" ? name : null;
}

/** Zones of this browser plus the selected one, which can have a newer name. */
export function timeZoneGroups(selected: string | null): TimeZoneGroup[] {
  const names = new Set(
    typeof Intl.supportedValuesOf === "function"
      ? Intl.supportedValuesOf("timeZone")
      : [],
  );
  const ownZone = browserTimeZone();
  if (ownZone) {
    names.add(ownZone);
  }
  if (selected) {
    names.add(selected);
  }

  const groups = new Map<string, TimeZoneGroup["zones"]>();
  for (const name of names) {
    const [region, ...places] = name.replaceAll("_", " ").split("/");
    const zone = {
      name,
      // The city comes first so that typing its name in the list finds it.
      label: places.length ? places.reverse().join(", ") : region,
    };
    const group = places.length ? region : OTHER_REGION;
    groups.set(group, [...(groups.get(group) ?? []), zone]);
  }

  return [...groups]
    .map(([region, zones]) => ({
      region,
      zones: zones.sort((a, b) => a.label.localeCompare(b.label, "en")),
    }))
    .sort((a, b) => a.region.localeCompare(b.region, "en"));
}

/** The date there, or of this device when the browser does not know the zone. */
export function localDate(timeZone: string | null, now: Date): string {
  try {
    return now.toLocaleDateString("en-CA", {
      timeZone: timeZone ?? undefined,
    });
  } catch {
    return now.toLocaleDateString("en-CA");
  }
}

/** False when either time is unknown, so that nobody is asked to change a right setting. */
export function deviceTimeDiffersFrom(timeZone: string, now: Date): boolean {
  const deviceZone = browserTimeZone();
  const deviceTime = deviceZone && describeLocalTime(deviceZone, now);
  const time = describeLocalTime(timeZone, now);
  return Boolean(deviceTime && time && deviceTime !== time);
}

/** Null when this browser does not know the zone. */
export function describeLocalTime(timeZone: string, now: Date): string | null {
  try {
    return new Intl.DateTimeFormat("en-US", {
      timeZone,
      weekday: "long",
      hour: "numeric",
      minute: "2-digit",
    }).format(now);
  } catch {
    return null;
  }
}
