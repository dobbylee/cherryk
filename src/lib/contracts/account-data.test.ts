import { describe, expect, it } from "vitest";
import { AccountDataFileSchema } from "./account-data";
import fixtures from "./fixtures/account-data.json";

describe("account data contract fixture", () => {
  it("accepts the data file unchanged", () => {
    expect(fixtures.version).toBe(1);
    expect(AccountDataFileSchema.parse(fixtures.accountDataFile)).toEqual(
      fixtures.accountDataFile,
    );
  });

  it.each(["choices", "answerExplanationEn", "detailTag"])(
    "rejects a quiz attempt with %s",
    (field) => {
      const [attempt] = fixtures.accountDataFile.quizAttempts;
      const file = {
        ...fixtures.accountDataFile,
        quizAttempts: [{ ...attempt, [field]: "leaked" }],
      };
      expect(AccountDataFileSchema.safeParse(file).success).toBe(false);
    },
  );
});
