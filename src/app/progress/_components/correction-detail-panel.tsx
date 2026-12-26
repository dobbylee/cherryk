import { useCallback, useEffect, useRef } from "react";
import { SectionError, SectionLoading } from "@/app/_components/page-section";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { ApiRequestError } from "@/lib/api/client";
import { fetchCorrectionDetail } from "@/lib/api/corrections";
import { LearningCategoryLabels } from "@/lib/learningCategoryLabels";
import { useCorrectionDeletion } from "../_hooks/use-correction-deletion";
import { useSectionData } from "../_hooks/use-section-data";
import { MistakeNote } from "./mistake-note";

export function CorrectionDetailPanel({
  correctionId,
  onBusyChange,
  onGone,
  session,
  userId,
}: {
  correctionId: string;
  onBusyChange: (isBusy: boolean) => void;
  onGone: (result: string) => void;
  session: AuthSession;
  userId: string;
}) {
  const fetchDetail = useCallback(
    () => fetchCorrectionDetail(correctionId),
    [correctionId],
  );
  const { data, error, reload } = useSectionData(userId, session, fetchDetail, {
    opensLater: true,
  });
  // The account was confirmed, so the correction itself no longer exists.
  const isGone =
    error instanceof ApiRequestError && error.code === "correction_not_found";

  useEffect(() => {
    if (isGone) {
      onGone("This correction was already deleted.");
    }
  }, [isGone, onGone]);

  if (error) {
    return (
      <SectionError
        message="We couldn’t load this correction."
        onRetry={reload}
      />
    );
  }
  if (!data) {
    return <SectionLoading message="Loading this correction..." />;
  }

  return (
    <div className="grid gap-3">
      <dl className="grid gap-3 text-sm md:grid-cols-2">
        <TextBlock label="Original" value={data.originalText} />
        <TextBlock label="Corrected" value={data.correctedText} />
        {data.explanationEn ? (
          <TextBlock label="Explanation" value={data.explanationEn} />
        ) : null}
      </dl>
      {data.mistakes.length ? (
        <ul aria-label="Mistakes" className="grid gap-2">
          {data.mistakes.map((mistake, index) => (
            <li key={index}>
              <MistakeNote
                caption={LearningCategoryLabels[mistake.category]}
                mistake={mistake}
              />
            </li>
          ))}
        </ul>
      ) : null}
      <DeleteCorrection
        correctionId={correctionId}
        onBusyChange={onBusyChange}
        onGone={onGone}
        session={session}
        userId={userId}
      />
    </div>
  );
}

function DeleteCorrection({
  correctionId,
  onBusyChange,
  onGone,
  session,
  userId,
}: {
  correctionId: string;
  onBusyChange: (isBusy: boolean) => void;
  onGone: (result: string) => void;
  session: AuthSession;
  userId: string;
}) {
  const { cancel, confirm, errorMessage, step, start } = useCorrectionDeletion(
    correctionId,
    userId,
    session,
    { onBusyChange, onGone },
  );
  const openButtonRef = useRef<HTMLButtonElement | null>(null);
  const cancelButtonRef = useRef<HTMLButtonElement | null>(null);
  const isConfirming = step !== "idle";
  const wasConfirming = useRef(false);

  useEffect(() => {
    if (isConfirming) {
      cancelButtonRef.current?.focus();
    } else if (wasConfirming.current) {
      openButtonRef.current?.focus();
    }
    wasConfirming.current = isConfirming;
  }, [isConfirming]);

  if (!isConfirming) {
    return (
      <button
        className="button-danger w-full sm:w-fit"
        onClick={start}
        ref={openButtonRef}
        type="button"
      >
        Delete correction
      </button>
    );
  }

  return (
    <div
      aria-describedby={`delete-${correctionId}-effects`}
      aria-labelledby={`delete-${correctionId}-title`}
      className="grid gap-3 rounded-xl border border-[var(--danger-line)] p-4"
      role="group"
    >
      <div>
        <p className="text-sm font-bold" id={`delete-${correctionId}-title`}>
          Delete this correction?
        </p>
        <p
          className="mt-1 text-sm leading-6 text-[var(--muted)]"
          id={`delete-${correctionId}-effects`}
        >
          This also removes its learning activity and may change your streak.
          This can’t be undone.
        </p>
      </div>
      <div aria-live="polite">
        {errorMessage ? <p className="status-error">{errorMessage}</p> : null}
      </div>
      <div className="flex flex-col gap-2 sm:flex-row">
        {/* aria-disabled keeps the focus here while the request runs. */}
        <button
          aria-disabled={step === "deleting"}
          className="button-danger"
          onClick={() => void confirm()}
          type="button"
        >
          {step === "deleting" ? "Deleting..." : "Yes, delete it"}
        </button>
        <button
          className="button-secondary"
          disabled={step === "deleting"}
          onClick={cancel}
          ref={cancelButtonRef}
          type="button"
        >
          Keep it
        </button>
      </div>
    </div>
  );
}

function TextBlock({ label, value }: { label: string; value: string }) {
  return (
    <div className="min-w-0 rounded-xl border border-[var(--line)] bg-[var(--panel-soft)] p-3">
      <dt className="text-xs font-semibold text-[var(--muted)]">{label}</dt>
      <dd className="mt-1 leading-6 break-words whitespace-pre-wrap text-[var(--foreground-soft)]">
        {value}
      </dd>
    </div>
  );
}
