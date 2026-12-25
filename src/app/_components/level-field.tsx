import { UserLevels, type UserLevel } from "@/lib/contracts/common";
import { UserLevelLabels } from "@/lib/userLevelLabels";

export function LevelField({
  disabled,
  onChange,
  value,
}: {
  disabled: boolean;
  onChange: (level: UserLevel) => void;
  value: UserLevel;
}) {
  return (
    <fieldset disabled={disabled}>
      <legend className="text-sm font-bold">Your Korean level</legend>
      <div className="mt-3 grid gap-2 sm:grid-cols-3">
        {UserLevels.map((level) => (
          <label className="choice-card" key={level}>
            <input
              checked={value === level}
              name="level"
              onChange={() => onChange(level)}
              type="radio"
              value={level}
            />
            <span className="min-w-0">
              <span className="block text-sm font-bold">
                {UserLevelLabels[level].name}
              </span>
              <span className="mt-0.5 block text-xs leading-5 text-[var(--muted)]">
                {UserLevelLabels[level].description}
              </span>
            </span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}
