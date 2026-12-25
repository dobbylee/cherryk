import { describe, expect, it } from "vitest";
import { AccountDeletionRequestSchema } from "./account-deletion";
import { ApiErrorSchema } from "./common";
import fixtures from "./fixtures/account-deletion.json";

describe("account deletion contract fixtures", () => {
  it("accepts the request and the error unchanged", () => {
    expect(fixtures.version).toBe(1);
    expect(
      AccountDeletionRequestSchema.parse(fixtures.accountDeletionRequest),
    ).toEqual(fixtures.accountDeletionRequest);
    expect(ApiErrorSchema.parse(fixtures.accountChangedError)).toEqual(
      fixtures.accountChangedError,
    );
  });

  it.each(fixtures.invalidAccountDeletionRequests)(
    "rejects the request %j",
    (request) => {
      expect(AccountDeletionRequestSchema.safeParse(request).success).toBe(
        false,
      );
    },
  );
});
