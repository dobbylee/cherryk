import { describeLocalTime, timeZoneGroups } from "@/lib/timeZones";

export function TimeZoneField({
  disabled,
  note,
  onChange,
  value,
}: {
  disabled: boolean;
  note?: string;
  onChange: (timeZone: string) => void;
  value: string | null;
}) {
  const localTime = value ? describeLocalTime(value, new Date()) : null;

  return (
    <div>
      <label className="block text-sm font-bold" htmlFor="time-zone">
        Your time zone
      </label>
      <select
        aria-describedby="time-zone-help"
        className="form-control mt-3 min-h-11 px-3 text-base sm:max-w-sm"
        disabled={disabled}
        id="time-zone"
        onChange={(event) => onChange(event.target.value)}
        required
        value={value ?? ""}
      >
        {value ? null : (
          <option disabled value="">
            Choose the nearest city
          </option>
        )}
        {timeZoneGroups(value).map(({ region, zones }) => (
          <optgroup key={region} label={region}>
            {zones.map((zone) => (
              <option key={zone.name} value={zone.name}>
                {zone.label}
              </option>
            ))}
          </optgroup>
        ))}
      </select>
      <p
        className="mt-2 text-xs leading-5 text-[var(--muted)]"
        id="time-zone-help"
      >
        {localTime ? `It’s ${localTime} there now. ` : ""}
        Choose a city that shares your local time.{note ? ` ${note}` : ""}
      </p>
    </div>
  );
}
