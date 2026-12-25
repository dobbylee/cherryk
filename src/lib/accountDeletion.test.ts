import { afterEach, describe, expect, it, vi } from "vitest";
import { AccountDeletionRequestSchema } from "./contracts/account-deletion";
import {
  checkAccountDeletion,
  requestAccountDeletion,
} from "./accountDeletion";

const user = { id: "1", displayName: "Learner", level: "beginner" };
const DELETION = "/api/v1/account/deletion";

type Answer = () => Response;
let refreshCode = "unauthorized";
const noContent: Answer = () => new Response(null, { status: 204 });
const signedIn: Answer = () => Response.json({ user });
const signedOut: Answer = () => Response.json({ user: null });
const otherAccount: Answer = () =>
  Response.json({ user: { ...user, id: "2" } });
const failure =
  (status: number, code = "error"): Answer =>
  () =>
    Response.json({ error: { code, message: "Failed." } }, { status });
// The refresh after this 401 finds the session revoked.
const revoked: Answer = () => {
  refreshCode = "session_revoked";
  return failure(401)();
};
const networkError: Answer = () => {
  throw new TypeError("Failed to fetch");
};

function stubServer(deletion: Answer, me: Answer) {
  refreshCode = "unauthorized";
  const deletionBodies: unknown[] = [];
  vi.stubGlobal("fetch", async (path: string, init?: RequestInit) => {
    if (path === DELETION) {
      deletionBodies.push(JSON.parse(String(init?.body)));
      return deletion();
    }
    if (path === "/api/auth/refresh") return failure(401, refreshCode)();
    if (path === "/api/v1/auth/me") return me();
    throw new Error(`Unexpected request: ${path}`);
  });
  return deletionBodies;
}

describe("account deletion outcome", () => {
  afterEach(() => vi.unstubAllGlobals());

  it.each([
    ["204", noContent, networkError, "deleted"],
    ["500, then signed out", failure(500), signedOut, "probably-deleted"],
    ["500, then a final 401", failure(500), failure(401), "probably-deleted"],
    ["500, then a revoked session", failure(500), revoked, "signed-out"],
    ["500, still signed in", failure(500), signedIn, "still-there"],
    [
      "500, then another account",
      failure(500),
      otherAccount,
      "account-changed-unclear",
    ],
    ["500, then no answer", failure(500), failure(503), "unknown"],
    ["no answer, then signed out", networkError, signedOut, "probably-deleted"],
    ["no answer at all", networkError, networkError, "unknown"],
    ["400", failure(400), networkError, "not-deleted"],
    ["403", failure(403), networkError, "not-deleted"],
    [
      "409 account_changed",
      failure(409, "account_changed"),
      networkError,
      "account-changed",
    ],
    ["a final 401", failure(401), networkError, "signed-out"],
    ["a revoked session", revoked, networkError, "signed-out"],
  ])("reads %s", async (_name, deletion, me, outcome) => {
    const bodies = stubServer(deletion, me);
    await expect(requestAccountDeletion(user.id, false)).resolves.toBe(outcome);
    expect(bodies).toEqual([{ confirmation: "DELETE", userId: user.id }]);
    expect(AccountDeletionRequestSchema.parse(bodies[0])).toEqual(bodies[0]);
  });

  it.each([
    ["401", failure(401), networkError, "probably-deleted"],
    ["a revoked session", revoked, networkError, "signed-out"],
    [
      "409 account_changed",
      failure(409, "account_changed"),
      otherAccount,
      "account-changed-unclear",
    ],
    ["403", failure(403), signedIn, "still-there"],
  ])(
    "reads %s after an earlier unclear answer",
    async (_name, deletion, me, outcome) => {
      stubServer(deletion, me);
      await expect(requestAccountDeletion(user.id, true)).resolves.toBe(
        outcome,
      );
    },
  );

  it("does not ask for deletion again when it only checks", async () => {
    const bodies = stubServer(noContent, signedOut);
    await expect(checkAccountDeletion(user.id)).resolves.toBe(
      "probably-deleted",
    );
    expect(bodies).toEqual([]);
  });
});
