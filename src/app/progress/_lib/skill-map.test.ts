import { describe, expect, it } from "vitest";
import type { LearningSkill } from "@/lib/contracts/learning";
import { knownNeighbours, MAP, mapPoint, shareCorrect } from "./skill-map";

function skill(
  state: LearningSkill["state"],
  correctCount: number,
  evidenceCount: number,
): LearningSkill {
  return {
    category: "particles",
    state,
    correctCount,
    evidenceCount,
    writingCount: 0,
    lastEvidenceAt: null,
  };
}

describe("skill map", () => {
  it("never turns too few results into a value", () => {
    expect(shareCorrect(skill("not_enough_data", 0, 0))).toBeNull();
    expect(shareCorrect(skill("not_enough_data", 2, 2))).toBeNull();
    expect(shareCorrect(skill("needs_work", 0, 3))).toBe(0);
    expect(shareCorrect(skill("improving", 2, 3))).toBe(67);
    expect(shareCorrect(skill("strong", 10, 10))).toBe(100);
  });

  it("starts at the top, goes clockwise, and keeps 0% away from the middle", () => {
    const top = mapPoint(0, 6, 100);
    expect(top.x).toBeCloseTo(MAP.x);
    expect(top.y).toBeCloseTo(MAP.y - MAP.radius);
    expect(mapPoint(1, 6, 100).x).toBeGreaterThan(MAP.x);
    expect(mapPoint(3, 6, 0).y).toBeGreaterThan(MAP.y + 8);
  });

  it("connects only neighbours that both have a value", () => {
    expect(knownNeighbours([0, 50, 80, 10, 20, 30])).toEqual([
      0, 1, 2, 3, 4, 5,
    ]);
    expect(knownNeighbours([0, null, 80, null, null, 30])).toEqual([5]);
    expect(knownNeighbours([null, null, null, null, null, null])).toEqual([]);
  });
});
