import { describe, expect, it } from "vitest";
import fixture from "./fixtures/learning-classification.json";
import { GrammarTags } from "./grammar-tags";
import {
  LearningCategories,
  LearningCategorySchema,
} from "./learning-categories";

// The backend checks its enums against the same fixture.
describe("learning classification fixture", () => {
  it("lists the same categories in the same order", () => {
    expect(fixture.version).toBe(1);
    expect(LearningCategories).toEqual(fixture.categories);
  });

  it("assigns a known category to every v1 grammar tag", () => {
    expect(Object.keys(fixture.grammarTagCategories)).toEqual([...GrammarTags]);
    for (const category of Object.values(fixture.grammarTagCategories)) {
      expect(LearningCategorySchema.safeParse(category).success).toBe(true);
    }
  });
});
