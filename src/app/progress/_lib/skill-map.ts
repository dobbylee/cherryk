import type { LearningSkill } from "@/lib/contracts/learning";

export const MAP = { width: 340, height: 264, x: 170, y: 132, radius: 92 };

/** The middle stays free, so that 0% is a visible point and not a missing one. */
const INNER = 0.14;

export type MapPoint = { x: number; y: number };

/** Percent, or null while there are too few results to say anything. */
export function shareCorrect({
  correctCount,
  evidenceCount,
  state,
}: LearningSkill): number | null {
  return state === "not_enough_data"
    ? null
    : Math.round((100 * correctCount) / evidenceCount);
}

/** Place of a percentage on an axis. The first axis points up, the rest go clockwise. */
export function mapPoint(
  axis: number,
  axes: number,
  percent: number,
): MapPoint {
  const angle = (2 * Math.PI * axis) / axes - Math.PI / 2;
  const distance = MAP.radius * (INNER + (1 - INNER) * (percent / 100));
  return {
    x: MAP.x + distance * Math.cos(angle),
    y: MAP.y + distance * Math.sin(angle),
  };
}

export function toPath(points: MapPoint[]) {
  return points.map(({ x, y }) => `${x.toFixed(1)},${y.toFixed(1)}`).join(" ");
}

/** Pairs of neighbours that both have a value. Nothing is drawn across a gap. */
export function knownNeighbours(shares: (number | null)[]): number[] {
  return shares.flatMap((share, axis) =>
    share !== null && shares[(axis + 1) % shares.length] !== null ? [axis] : [],
  );
}
