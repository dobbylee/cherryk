import type {
  AdminQuizClassificationRequest,
  AdminQuizUpdateRequest,
  QuizDraftInput,
  QuizRejectionReason,
} from "@/lib/contracts/quiz";
import {
  AdminQuizClassificationResponseSchema,
  AdminQuizDeleteResponseSchema,
  AdminQuizDraftGenerationResponseSchema,
  AdminQuizTagCountsResponseSchema,
  AdminQuizUpdateResponseSchema,
  AdminUnclassifiedQuizzesResponseSchema,
} from "@/lib/contracts/quiz";
import { fetchJson } from "./client";

export function getAdminQuizTagCounts() {
  return fetchJson(
    "/api/v1/admin/quizzes/tag-counts",
    AdminQuizTagCountsResponseSchema,
  );
}

export function generateAdminQuizDrafts(input: QuizDraftInput) {
  return fetchJson(
    "/api/v1/admin/quizzes/generate-drafts",
    AdminQuizDraftGenerationResponseSchema,
    {
      method: "POST",
      body: JSON.stringify(input),
    },
  );
}

export function updateAdminQuiz(quizId: string, input: AdminQuizUpdateRequest) {
  return fetchJson(
    `/api/v1/admin/quizzes/${quizId}`,
    AdminQuizUpdateResponseSchema,
    {
      method: "PATCH",
      body: JSON.stringify(input),
    },
  );
}

export function deleteAdminQuizDraft(
  quizId: string,
  reason?: QuizRejectionReason,
) {
  const query = reason ? `?${new URLSearchParams({ reason }).toString()}` : "";
  return fetchJson(
    `/api/v1/admin/quizzes/${quizId}${query}`,
    AdminQuizDeleteResponseSchema,
    {
      method: "DELETE",
    },
  );
}

export function getUnclassifiedAdminQuizzes(cursor?: string) {
  const query = cursor ? `?${new URLSearchParams({ cursor }).toString()}` : "";
  return fetchJson(
    `/api/v1/admin/quizzes/unclassified${query}`,
    AdminUnclassifiedQuizzesResponseSchema,
  );
}

export function classifyAdminQuiz(
  quizId: string,
  input: AdminQuizClassificationRequest,
) {
  return fetchJson(
    `/api/v1/admin/quizzes/${quizId}/classification`,
    AdminQuizClassificationResponseSchema,
    {
      method: "PATCH",
      body: JSON.stringify(input),
    },
  );
}
