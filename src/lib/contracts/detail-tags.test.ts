import { describe, expect, it } from "vitest";
import {
  categoryOfDetailTag,
  DetailTags,
  ErrorPatterns,
  legacyTagOf,
} from "./detail-tags";
import fixture from "./fixtures/learning-classification.json";

// The backend checks its enums against the same fixture.
describe("detail tags", () => {
  it("match the shared classification fixture", () => {
    expect(
      DetailTags.map((code) => ({
        code,
        category: categoryOfDetailTag(code),
        tag: legacyTagOf(code),
        tagWhenOmission: legacyTagOf(code, "omission"),
      })),
    ).toEqual(fixture.detailTags);
  });

  it("derive a different v1 tag only for an omission", () => {
    for (const detailTag of DetailTags) {
      for (const pattern of ErrorPatterns) {
        if (pattern !== "omission") {
          expect(legacyTagOf(detailTag, pattern)).toBe(legacyTagOf(detailTag));
        }
      }
    }
  });
});
