import { afterEach, describe, expect, it, vi } from "vitest";
import {
  classifyAdminQuiz,
  deleteAdminQuizDraft,
  generateAdminQuizDrafts,
  getAdminQuizTagCounts,
  getUnclassifiedAdminQuizzes,
  updateAdminQuiz,
} from "./adminQuizzes";

describe("admin quiz API helpers", () => {
  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("gets current quiz counts for every tag", async () => {
    const tagCounts = [
      "particle_subject",
      "particle_topic",
      "particle_object",
      "particle_location",
      "verb_conjugation",
      "honorific",
      "spacing",
      "word_choice",
      "sentence_order",
      "missing_word",
      "unnatural",
    ].map((tag, index) => ({
      tag,
      totalCount: index,
      approvedCount: index,
      draftCount: 0,
    }));
    const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
      expect(input).toBe("/api/v1/admin/quizzes/tag-counts");
      return Response.json({ tagCounts });
    });

    vi.stubGlobal("fetch", fetchMock);

    await expect(getAdminQuizTagCounts()).resolves.toEqual({ tagCounts });
  });

  it("generates quiz drafts with the current account session", async () => {
    const fetchMock = vi.fn(
      async (input: RequestInfo | URL, init?: RequestInit) => {
        const headers = new Headers(init?.headers);
        expect(input).toBe("/api/v1/admin/quizzes/generate-drafts");
        expect(init?.method).toBe("POST");
        expect([...headers.keys()]).toEqual(["content-type"]);
        expect(init?.body).toBe(
          JSON.stringify({
            quizType: "grammar",
            tag: "particle_object",
            difficulty: "beginner",
            count: 2,
          }),
        );
        return Response.json({ drafts: [] });
      },
    );

    vi.stubGlobal("fetch", fetchMock);

    await expect(
      generateAdminQuizDrafts({
        quizType: "grammar",
        tag: "particle_object",
        difficulty: "beginner",
        count: 2,
      }),
    ).resolves.toEqual({ drafts: [] });
  });

  it("updates a quiz with the current account session", async () => {
    const fetchMock = vi.fn(
      async (input: RequestInfo | URL, init?: RequestInit) => {
        const headers = new Headers(init?.headers);
        expect(input).toBe("/api/v1/admin/quizzes/111");
        expect(init?.method).toBe("PATCH");
        expect([...headers.keys()]).toEqual(["content-type"]);
        expect(init?.body).toBe(
          JSON.stringify({
            status: "approved",
          }),
        );
        return Response.json({
          quiz: {
            id: "111",
            status: "approved",
          },
        });
      },
    );

    vi.stubGlobal("fetch", fetchMock);

    await expect(
      updateAdminQuiz("111", {
        status: "approved",
      }),
    ).resolves.toEqual({
      quiz: {
        id: "111",
        status: "approved",
      },
    });
  });

  it("reads unclassified quizzes page by page", async () => {
    const fetchMock = vi.fn(async () =>
      Response.json({ quizzes: [], nextCursor: "MTox" }),
    );
    vi.stubGlobal("fetch", fetchMock);

    await expect(getUnclassifiedAdminQuizzes()).resolves.toEqual({
      quizzes: [],
      nextCursor: "MTox",
    });
    await getUnclassifiedAdminQuizzes("MTox");
    expect(fetchMock.mock.calls.map(([input]: unknown[]) => input)).toEqual([
      "/api/v1/admin/quizzes/unclassified",
      "/api/v1/admin/quizzes/unclassified?cursor=MTox",
    ]);
  });

  it("fills the classification of an approved quiz", async () => {
    const quiz = {
      id: "111",
      category: "verb_endings",
      detailTag: "ending_tense",
    };
    const fetchMock = vi.fn(
      async (input: RequestInfo | URL, init?: RequestInit) => {
        expect(input).toBe("/api/v1/admin/quizzes/111/classification");
        expect(init?.method).toBe("PATCH");
        expect(init?.body).toBe(JSON.stringify({ detailTag: "ending_tense" }));
        return Response.json({ quiz });
      },
    );
    vi.stubGlobal("fetch", fetchMock);

    await expect(
      classifyAdminQuiz("111", { detailTag: "ending_tense" }),
    ).resolves.toEqual({ quiz });
  });

  it("deletes a rejected draft with the current account session", async () => {
    const fetchMock = vi.fn(
      async (input: RequestInfo | URL, init?: RequestInit) => {
        const headers = new Headers(init?.headers);
        expect(input).toBe("/api/v1/admin/quizzes/111");
        expect(init?.method).toBe("DELETE");
        expect([...headers.keys()]).toEqual([]);
        return Response.json({
          deletedQuizId: "111",
        });
      },
    );

    vi.stubGlobal("fetch", fetchMock);

    await expect(deleteAdminQuizDraft("111")).resolves.toEqual({
      deletedQuizId: "111",
    });
  });

  it("sends an optional rejection reason code without a request body", async () => {
    const fetchMock = vi.fn(
      async (input: RequestInfo | URL, init?: RequestInit) => {
        expect(input).toBe("/api/v1/admin/quizzes/111?reason=wrong_answer");
        expect(init?.method).toBe("DELETE");
        expect(init?.body).toBeUndefined();
        return Response.json({
          deletedQuizId: "111",
        });
      },
    );

    vi.stubGlobal("fetch", fetchMock);

    await expect(deleteAdminQuizDraft("111", "wrong_answer")).resolves.toEqual({
      deletedQuizId: "111",
    });
  });
});
