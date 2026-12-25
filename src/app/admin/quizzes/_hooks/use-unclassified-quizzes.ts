"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import {
  classifyAdminQuiz,
  getUnclassifiedAdminQuizzes,
} from "@/lib/api/adminQuizzes";
import { ApiRequestError } from "@/lib/api/client";
import type {
  AdminQuizClassificationRequest,
  AdminUnclassifiedQuiz,
  AdminUnclassifiedQuizzesResponse,
} from "@/lib/contracts/quiz";
import { invalidateLatestRequest, runLatestRequest } from "@/lib/latestRequest";
import { detailTagOptions } from "../_lib/unclassified-options";

/** Shown on the quiz with quizId, or at the top of the section without one. */
export type UnclassifiedNotice = {
  quizId: string | null;
  text: string;
  tone: "save" | "error";
};

// The quiz no longer belongs in this list, whoever changed it.
const RESOLVED_ELSEWHERE = [
  "classification_already_set",
  "quiz_not_approved",
  "quiz_not_found",
];

export function useUnclassifiedQuizzes() {
  const [quizzes, setQuizzes] = useState<AdminUnclassifiedQuiz[]>([]);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [isLoading, setIsLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [savingId, setSavingId] = useState<string | null>(null);
  const [notice, setNotice] = useState<UnclassifiedNotice | null>(null);
  const [removal, setRemoval] = useState<{ nextQuizId: string | null } | null>(
    null,
  );
  const requestTracker = useRef(0);

  const loadPage = useCallback(async (cursor?: string) => {
    const result = await runLatestRequest(requestTracker, () =>
      getUnclassifiedAdminQuizzes(cursor),
    );
    if (result.status === "stale") {
      return;
    }
    if (result.status === "success") {
      const page: AdminUnclassifiedQuizzesResponse = result.value;
      setQuizzes((current) =>
        cursor ? [...current, ...page.quizzes] : page.quizzes,
      );
      setNextCursor(page.nextCursor);
      setLoadError(null);
    } else {
      setLoadError(
        errorMessage(result.error, "Unclassified quizzes could not be loaded."),
      );
    }
    setIsLoading(false);
  }, []);

  useEffect(() => {
    const tracker = requestTracker;
    void loadPage();
    return () => invalidateLatestRequest(tracker);
  }, [loadPage]);

  function load(cursor?: string) {
    if (isLoading || savingId !== null) {
      return;
    }
    setIsLoading(true);
    setLoadError(null);
    setNotice(null);
    void loadPage(cursor);
  }

  async function classify(
    quizId: string,
    input: AdminQuizClassificationRequest,
  ) {
    if (isLoading || savingId !== null) {
      return;
    }
    setSavingId(quizId);
    setNotice(null);
    try {
      await classifyAdminQuiz(quizId, input);
      removeQuiz(quizId, "Detail tag saved.", "save");
    } catch (error) {
      const text = errorMessage(error, "Detail tag could not be saved.");
      if (
        error instanceof ApiRequestError &&
        RESOLVED_ELSEWHERE.includes(error.code ?? "")
      ) {
        removeQuiz(quizId, text, "error");
      } else {
        setNotice({ quizId, text, tone: "error" });
      }
    } finally {
      setSavingId(null);
    }
  }

  /** The result is shown where the admin continues: on the quiz that moves up. */
  function removeQuiz(
    quizId: string,
    result: string,
    tone: UnclassifiedNotice["tone"],
  ) {
    const next = quizzes[quizzes.findIndex((quiz) => quiz.id === quizId) + 1];
    const nextQuizId =
      next && detailTagOptions(next).length > 0 ? next.id : null;
    setQuizzes((current) => current.filter((quiz) => quiz.id !== quizId));
    setNotice({ quizId: nextQuizId, text: `Quiz ${quizId}: ${result}`, tone });
    setRemoval({ nextQuizId });
  }

  return {
    quizzes,
    hasMore: nextCursor !== null,
    isLoading,
    loadError,
    savingId,
    notice,
    removal,
    refresh: () => load(),
    loadMore: () => load(nextCursor ?? undefined),
    classify,
  };
}

function errorMessage(error: unknown, fallback: string) {
  return error instanceof Error ? error.message : fallback;
}
