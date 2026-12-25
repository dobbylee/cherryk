import { describe, expect, it } from "vitest";
import {
  buildAdminQuizUpdateRequest,
  toEditableAdminQuizDraft,
  withSavedClassification,
  type EditableAdminQuizDraft,
} from "./adminQuizReview";

const editableDraft: EditableAdminQuizDraft = {
  id: "111",
  quizType: "grammar",
  tag: "particle_object",
  difficulty: "beginner",
  questionEn: "Choose the correct particle.",
  sentenceKo: "저는 사과( ) 먹어요.",
  choices: [
    { text: "은", isCorrect: false },
    { text: "를", isCorrect: true },
    { text: "에", isCorrect: false },
    { text: "이", isCorrect: false },
  ],
  answerExplanationEn: "Use 를 because 사과 is the direct object of 먹어요.",
};

describe("buildAdminQuizUpdateRequest", () => {
  it("builds editable quiz fields without review metadata", () => {
    expect(buildAdminQuizUpdateRequest(editableDraft)).not.toHaveProperty(
      "status",
    );
  });

  it("sends the tag only while the detail tag is unknown", () => {
    expect(buildAdminQuizUpdateRequest(editableDraft)).toMatchObject({
      tag: "particle_object",
    });
    expect(
      buildAdminQuizUpdateRequest({
        ...editableDraft,
        errorPattern: "omission",
      }),
    ).not.toHaveProperty("errorPattern");

    const update = buildAdminQuizUpdateRequest({
      ...editableDraft,
      detailTag: "particle_topic",
      errorPattern: "omission",
    });
    expect(update).toMatchObject({
      detailTag: "particle_topic",
      errorPattern: "omission",
    });
    expect(update).not.toHaveProperty("tag");
  });

  it("omits a pattern that the detail tag cannot have", () => {
    const draft: EditableAdminQuizDraft = {
      ...editableDraft,
      detailTag: "spacing",
      errorPattern: "omission",
    };
    const update = buildAdminQuizUpdateRequest(draft);
    expect(update).not.toHaveProperty("errorPattern");
    expect(withSavedClassification(draft, update!)).toMatchObject({
      detailTag: "spacing",
      savedDetailTag: "spacing",
      errorPattern: undefined,
      savedErrorPattern: undefined,
    });
  });

  it("does not send editor bookkeeping", () => {
    const draft = toEditableAdminQuizDraft({
      ...editableDraft,
      detailTag: "particle_object",
    });
    expect(draft.savedDetailTag).toBe("particle_object");
    expect(Object.keys(buildAdminQuizUpdateRequest(draft)!).sort()).toEqual([
      "answerExplanationEn",
      "choices",
      "detailTag",
      "difficulty",
      "questionEn",
      "sentenceKo",
    ]);
  });

  it("trims quiz fields before update", () => {
    expect(
      buildAdminQuizUpdateRequest({
        ...editableDraft,
        questionEn: "  Choose the correct particle.  ",
        sentenceKo: "  저는 사과( ) 먹어요.  ",
        choices: [
          { text: " 은 ", isCorrect: false },
          { text: " 를 ", isCorrect: true },
          { text: " 에 ", isCorrect: false },
          { text: " 이 ", isCorrect: false },
        ],
        answerExplanationEn:
          "  Use 를 because 사과 is the direct object of 먹어요.  ",
      }),
    ).toMatchObject({
      questionEn: "Choose the correct particle.",
      sentenceKo: "저는 사과( ) 먹어요.",
      choices: [
        { text: "은", isCorrect: false, sortOrder: 0 },
        { text: "를", isCorrect: true, sortOrder: 1 },
        { text: "에", isCorrect: false, sortOrder: 2 },
        { text: "이", isCorrect: false, sortOrder: 3 },
      ],
      answerExplanationEn:
        "Use 를 because 사과 is the direct object of 먹어요.",
    });
  });

  it("rejects updates without exactly one correct answer", () => {
    expect(
      buildAdminQuizUpdateRequest({
        ...editableDraft,
        choices: editableDraft.choices.map((choice) => ({
          ...choice,
          isCorrect: false,
        })),
      }),
    ).toBeNull();
  });

  it("omits the Korean sentence from vocabulary updates", () => {
    expect(
      buildAdminQuizUpdateRequest({
        ...editableDraft,
        quizType: "vocabulary",
        tag: "word_choice",
        questionEn: "A place where people can borrow books.",
        sentenceKo: null,
        choices: [
          { text: "도서관", isCorrect: true },
          { text: "병원", isCorrect: false },
          { text: "학교", isCorrect: false },
          { text: "시장", isCorrect: false },
        ],
      }),
    ).not.toHaveProperty("sentenceKo");
  });
});
