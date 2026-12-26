import type { LearningSkill } from "@/lib/contracts/learning";
import type { LearningCategory } from "@/lib/contracts/learning-categories";
import {
  knownNeighbours,
  MAP,
  mapPoint,
  shareCorrect,
  toPath,
} from "../_lib/skill-map";

// The full names do not fit next to the map. They are in the list beside it.
const shortLabels: Record<LearningCategory, string> = {
  particles: "Particles",
  verb_endings: "Verb endings",
  word_choice: "Word choice",
  spelling_spacing: "Spelling",
  sentence_structure: "Sentences",
  politeness_style: "Politeness",
};

/**
 * 50% begins "Improving" and, with five or more results, 80% begins "Strong".
 * The outer ring is filled, so it is drawn first.
 */
const RINGS = [100, 80, 50, 0];

export function SkillMap({ skills }: { skills: LearningSkill[] }) {
  const axes = skills.length;
  const shares = skills.map(shareCorrect);
  const ring = (percent: number) =>
    toPath(skills.map((_, axis) => mapPoint(axis, axes, percent)));
  const neighbours = knownNeighbours(shares).map((axis) => {
    const next = (axis + 1) % axes;
    return {
      axis,
      from: mapPoint(axis, axes, shares[axis] ?? 0),
      to: mapPoint(next, axes, shares[next] ?? 0),
      base: [mapPoint(next, axes, 0), mapPoint(axis, axes, 0)],
    };
  });

  return (
    <svg
      aria-label="Map of your share of correct results in each area. The list has the same numbers."
      className="mx-auto block h-auto w-full max-w-[24rem]"
      role="img"
      viewBox={`0 0 ${MAP.width} ${MAP.height}`}
    >
      {RINGS.map((percent) => (
        <polygon
          fill={percent === 100 ? "var(--panel-soft)" : "none"}
          key={percent}
          points={ring(percent)}
          stroke="var(--line)"
        />
      ))}
      {skills.map(({ category }, axis) => {
        const start = mapPoint(axis, axes, 0);
        const end = mapPoint(axis, axes, 100);
        return (
          <line
            key={category}
            stroke="var(--line)"
            strokeDasharray={shares[axis] === null ? "3 4" : undefined}
            x1={start.x}
            x2={end.x}
            y1={start.y}
            y2={end.y}
          />
        );
      })}

      {neighbours.map(({ axis, base, from, to }) => (
        <polygon
          fill="var(--accent)"
          fillOpacity="0.18"
          key={axis}
          points={toPath([from, to, ...base])}
        />
      ))}
      {neighbours.map(({ axis, from, to }) => (
        <line
          key={axis}
          stroke="var(--accent)"
          strokeLinecap="round"
          strokeWidth="2"
          x1={from.x}
          x2={to.x}
          y1={from.y}
          y2={to.y}
        />
      ))}
      {shares.map((share, axis) => {
        if (share === null) return null;
        const start = mapPoint(axis, axes, 0);
        const { x, y } = mapPoint(axis, axes, share);
        // Without a value on either side there is no area to show how far out it is.
        const isAlone =
          shares[(axis + 1) % axes] === null &&
          shares[(axis + axes - 1) % axes] === null;
        return (
          <g key={skills[axis].category}>
            {isAlone ? (
              <line
                stroke="var(--accent)"
                strokeWidth="2"
                x1={start.x}
                x2={x}
                y1={start.y}
                y2={y}
              />
            ) : null}
            <circle
              cx={x}
              cy={y}
              fill="var(--accent)"
              r="5"
              stroke="var(--panel)"
              strokeWidth="2"
            />
          </g>
        );
      })}

      {skills.map(({ category }, axis) => {
        const { x, y } = mapPoint(axis, axes, 100);
        const side = Math.sign(Math.round(x - MAP.x));
        const top = side ? y - 2 : y < MAP.y ? y - 20 : y + 16;
        return (
          <text
            className="fill-[var(--foreground)] text-[12px] font-semibold"
            key={category}
            textAnchor={side > 0 ? "start" : side < 0 ? "end" : "middle"}
            x={x + side * 9}
            y={top}
          >
            {shortLabels[category]}
            <tspan
              className="fill-[var(--muted)] text-[11px]"
              dy="14"
              x={x + side * 9}
            >
              {shares[axis] === null ? "–" : `${shares[axis]}%`}
            </tspan>
          </text>
        );
      })}
    </svg>
  );
}
