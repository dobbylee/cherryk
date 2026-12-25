import {
  hasErrorPattern,
  type DetailTag,
  type ErrorPattern,
} from "./contracts/detail-tags";
import type { AdminQuizDraft, AdminQuizUpdateRequest } from "./contracts/quiz";

export type EditableAdminQuizChoice = {
  text: string;
  isCorrect: boolean;
};

export type EditableAdminQuizDraft = Omit<AdminQuizDraft, "choices"> & {
  choices: EditableAdminQuizChoice[];
  // What the server has stored. It can replace these values but not clear them.
  savedDetailTag?: DetailTag;
  savedErrorPattern?: ErrorPattern;
};

export function toEditableAdminQuizDraft(
  draft: AdminQuizDraft,
): EditableAdminQuizDraft {
  return {
    ...draft,
    choices: draft.choices.map((choice) => ({ ...choice })),
    savedDetailTag: draft.detailTag,
    savedErrorPattern: draft.errorPattern,
  };
}

/** Records a successful save so the editor knows what is stored. */
export function withSavedClassification(
  draft: EditableAdminQuizDraft,
  update: AdminQuizUpdateRequest,
): EditableAdminQuizDraft {
  if (!update.detailTag) {
    return draft;
  }
  return {
    ...draft,
    detailTag: update.detailTag,
    errorPattern: update.errorPattern,
    savedDetailTag: update.detailTag,
    savedErrorPattern: update.errorPattern,
  };
}

export function buildAdminQuizUpdateRequest(
  draft: EditableAdminQuizDraft,
): AdminQuizUpdateRequest | null {
  const sentenceKo = draft.sentenceKo?.trim() ?? null;
  const choices = draft.choices.map((choice, index) => ({
    text: choice.text.trim(),
    isCorrect: choice.isCorrect,
    sortOrder: index,
  }));

  if (
    !draft.questionEn.trim() ||
    (draft.quizType === "grammar" && !sentenceKo) ||
    (draft.quizType === "vocabulary" && sentenceKo !== null) ||
    !draft.answerExplanationEn.trim() ||
    choices.some((choice) => !choice.text) ||
    choices.filter((choice) => choice.isCorrect).length !== 1
  ) {
    return null;
  }

  return {
    ...classificationUpdate(draft),
    difficulty: draft.difficulty,
    questionEn: draft.questionEn.trim(),
    ...(sentenceKo ? { sentenceKo } : {}),
    choices,
    answerExplanationEn: draft.answerExplanationEn.trim(),
  };
}

/** The server derives the v1 tag from a detail tag, so only one of them is sent. */
function classificationUpdate(
  draft: EditableAdminQuizDraft,
): Pick<AdminQuizUpdateRequest, "tag" | "detailTag" | "errorPattern"> {
  if (!draft.detailTag) {
    return { tag: draft.tag };
  }
  return {
    detailTag: draft.detailTag,
    ...(draft.errorPattern && hasErrorPattern(draft.detailTag)
      ? { errorPattern: draft.errorPattern }
      : {}),
  };
}
