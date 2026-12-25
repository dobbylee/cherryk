"use client";

import { useEffect, useRef, useState } from "react";
import type { DetailTag, ErrorPattern } from "@/lib/contracts/detail-tags";
import type {
  AdminQuizClassificationRequest,
  AdminUnclassifiedQuiz,
} from "@/lib/contracts/quiz";
import { LearningCategoryLabels } from "@/lib/learningCategoryLabels";
import {
  useUnclassifiedQuizzes,
  type UnclassifiedNotice,
} from "../_hooks/use-unclassified-quizzes";
import { formatLabel } from "../_lib/admin-quiz-label";
import {
  detailTagOptions,
  errorPatternIsOptional,
  errorPatternOptions,
} from "../_lib/unclassified-options";
import { ClassificationFields } from "./classification-fields";

export function UnclassifiedQuizzes() {
  const {
    quizzes,
    hasMore,
    isLoading,
    loadError,
    savingId,
    notice,
    removal,
    refresh,
    loadMore,
    classify,
  } = useUnclassifiedQuizzes();
  const isBusy = isLoading || savingId !== null;
  const headingRef = useRef<HTMLHeadingElement>(null);

  // Removing a classified quiz also removes its focused button.
  useEffect(() => {
    if (!removal || document.activeElement !== document.body) {
      return;
    }
    const nextField = removal.nextQuizId
      ? document.getElementById(detailTagFieldId(removal.nextQuizId))
      : null;
    (nextField ?? headingRef.current)?.focus();
  }, [removal]);

  return (
    <section
      aria-labelledby="unclassified-heading"
      className="surface-card overflow-hidden"
    >
      <div className="flex flex-col gap-3 border-b border-[var(--line)] p-5 sm:flex-row sm:items-center sm:justify-between">
        <div>
          <p className="section-eyebrow">Approved quizzes</p>
          <h2
            className="mt-2 text-xl font-bold tracking-[-0.025em]"
            id="unclassified-heading"
            ref={headingRef}
            tabIndex={-1}
          >
            Unclassified
          </h2>
          <p className="mt-1 text-sm text-[var(--muted)]">
            These quizzes need a detail tag. A saved detail tag can only be
            changed in a new revision.
          </p>
        </div>
        <button
          aria-label="Refresh unclassified quizzes"
          className="button-secondary w-full sm:w-auto"
          disabled={isBusy}
          onClick={refresh}
          type="button"
        >
          {isLoading ? "Refreshing..." : "Refresh"}
        </button>
      </div>

      {loadError ? (
        <p
          className="border-b border-[var(--danger-line)] bg-[var(--danger-bg)] px-5 py-3 text-sm font-semibold text-[var(--danger)]"
          role="status"
        >
          {loadError}
        </p>
      ) : null}
      {notice && notice.quizId === null ? (
        <p
          className={`border-b px-5 py-3 text-sm font-semibold ${noticeClassName(notice.tone)}`}
          role="status"
        >
          {notice.text}
        </p>
      ) : null}

      {quizzes.length ? (
        <ul className="divide-y divide-[var(--line)]">
          {quizzes.map((quiz) => (
            <li key={quiz.id}>
              <UnclassifiedQuizItem
                isBusy={isBusy}
                isSaving={savingId === quiz.id}
                notice={notice?.quizId === quiz.id ? notice : null}
                onSave={(input) => void classify(quiz.id, input)}
                quiz={quiz}
              />
            </li>
          ))}
        </ul>
      ) : isLoading ? (
        <p className="p-5 text-sm text-[var(--muted)]" role="status">
          Loading unclassified quizzes...
        </p>
      ) : loadError ? null : (
        <p className="p-5 text-sm text-[var(--muted)]">
          {hasMore
            ? "More quizzes are waiting."
            : "Every approved quiz has a detail tag."}
        </p>
      )}

      {hasMore ? (
        <div className="border-t border-[var(--line)] p-5">
          <button
            className="button-secondary w-full sm:w-auto"
            disabled={isBusy}
            onClick={loadMore}
            type="button"
          >
            {isLoading ? "Loading..." : "Load more"}
          </button>
        </div>
      ) : null}
    </section>
  );
}

function UnclassifiedQuizItem({
  isBusy,
  isSaving,
  notice,
  onSave,
  quiz,
}: {
  isBusy: boolean;
  isSaving: boolean;
  notice: UnclassifiedNotice | null;
  onSave: (input: AdminQuizClassificationRequest) => void;
  quiz: AdminUnclassifiedQuiz;
}) {
  const [detailTag, setDetailTag] = useState<DetailTag | undefined>();
  const [errorPattern, setErrorPattern] = useState<ErrorPattern | undefined>(
    quiz.errorPattern,
  );
  const detailTags = detailTagOptions(quiz);
  const patterns = detailTag ? errorPatternOptions(quiz, detailTag) : [];

  function selectDetailTag(next: DetailTag | undefined) {
    setDetailTag(next);
    if (!next) {
      setErrorPattern(quiz.errorPattern);
      return;
    }
    const options = errorPatternOptions(quiz, next);
    setErrorPattern((current) =>
      current && options.includes(current)
        ? current
        : errorPatternIsOptional(quiz, next)
          ? undefined
          : options[0],
    );
  }

  return (
    <form
      aria-label={`Classify quiz ${quiz.id}`}
      className="grid gap-4 p-5 lg:grid-cols-[minmax(0,1fr)_320px]"
      onSubmit={(event) => {
        event.preventDefault();
        if (detailTag) {
          onSave({ detailTag, ...(errorPattern ? { errorPattern } : {}) });
        }
      }}
    >
      <div className="grid min-w-0 content-start gap-3">
        <div className="flex flex-wrap gap-2 text-xs font-semibold text-[var(--muted)]">
          {[
            `Quiz ${quiz.id}`,
            LearningCategoryLabels[quiz.category],
            `Tag: ${formatLabel(quiz.tag)}`,
            formatLabel(quiz.difficulty),
          ].map((label, index) => (
            <span
              className="rounded-full bg-[var(--accent-soft)] px-3 py-1"
              key={index}
            >
              {label}
            </span>
          ))}
        </div>
        <div>
          <p className="text-sm font-semibold">{quiz.questionEn}</p>
          {quiz.sentenceKo ? (
            <p className="mt-1 text-lg leading-8">{quiz.sentenceKo}</p>
          ) : null}
        </div>
        <ul className="flex flex-wrap gap-2 text-sm">
          {quiz.choices.map((choice, index) => (
            <li
              className={`rounded-xl border px-3 py-1.5 ${
                choice.isCorrect
                  ? "border-[var(--success)] bg-[var(--success-bg)] font-semibold text-[var(--success)]"
                  : "border-[var(--line-strong)] bg-white"
              }`}
              key={index}
            >
              {choice.text}
              {choice.isCorrect ? " · Correct" : ""}
            </li>
          ))}
        </ul>
        <p className="text-sm leading-6 text-[var(--muted)]">
          {quiz.answerExplanationEn}
        </p>
      </div>

      {detailTags.length ? (
        <div className="grid min-w-0 content-start gap-3">
          {notice ? (
            <p
              className={`rounded-xl border px-3 py-2 text-sm font-semibold ${noticeClassName(notice.tone)}`}
              role={notice.tone === "save" ? "status" : "alert"}
            >
              {notice.text}
            </p>
          ) : null}
          <ClassificationFields
            detailTag={detailTag}
            detailTags={detailTags}
            disabled={isBusy}
            errorPattern={errorPattern}
            errorPatterns={
              detailTag
                ? patterns
                : quiz.errorPattern
                  ? [quiz.errorPattern]
                  : []
            }
            idPrefix={fieldIdPrefix(quiz.id)}
            onDetailTagChange={selectDetailTag}
            onErrorPatternChange={setErrorPattern}
            unsetDetailTag
            unsetErrorPattern={
              detailTag ? errorPatternIsOptional(quiz, detailTag) : false
            }
          />
          <button
            className="button-primary w-full"
            disabled={!detailTag || isBusy}
            type="submit"
          >
            {isSaving ? "Saving..." : "Save detail tag"}
          </button>
        </div>
      ) : (
        <p className="text-sm text-[var(--muted)]">
          No detail tag fits both the tag and the category of this quiz. It
          needs a new revision.
        </p>
      )}
    </form>
  );
}

function fieldIdPrefix(quizId: string) {
  return `unclassified-${quizId}`;
}

function detailTagFieldId(quizId: string) {
  return `${fieldIdPrefix(quizId)}-detail-tag`;
}

function noticeClassName(tone: UnclassifiedNotice["tone"]) {
  return tone === "save"
    ? "border-[var(--success-line)] bg-[var(--success-bg)] text-[var(--success)]"
    : "border-[var(--danger-line)] bg-[var(--danger-bg)] text-[var(--danger)]";
}
