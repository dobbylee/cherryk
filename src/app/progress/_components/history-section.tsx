import { useRef, useState } from "react";
import { PageSection } from "@/app/_components/page-section";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { fetchCorrectionHistory } from "@/lib/api/corrections";
import type { CorrectionSummary } from "@/lib/contracts/correction";
import { formatDateTime } from "@/lib/formatTime";
import { LearningCategoryLabels } from "@/lib/learningCategoryLabels";
import { countLabel } from "../_lib/activity-calendar";
import { usePagedList } from "../_hooks/use-paged-list";
import { CorrectionDetailPanel } from "./correction-detail-panel";
import { LoadMore } from "./load-more";

export function HistorySection({
  onDeleted,
  session,
  userId,
}: {
  onDeleted: () => void;
  session: AuthSession;
  userId: string;
}) {
  const list = usePagedList(userId, session, fetchCorrectionHistory);
  const [openId, setOpenId] = useState<string | null>(null);
  // The open correction must stay open to show how its deletion ended.
  const [isDeleting, setIsDeleting] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  const headingRef = useRef<HTMLHeadingElement | null>(null);

  function handleGone(correctionId: string, result: string) {
    list.removeWhere((item) => item.correctionId === correctionId);
    setOpenId(null);
    setNotice(result);
    onDeleted();
    // The button that had the focus is gone.
    headingRef.current?.focus();
  }

  return (
    <PageSection
      description="Look back at what you wrote, or delete a correction you no longer want to keep."
      headingRef={headingRef}
      id="history-title"
      title="Past corrections"
    >
      <div>
        <div aria-live="polite">
          {notice ? <p className="status-success mb-4">{notice}</p> : null}
        </div>
        <div className="grid gap-4">
          {list.items?.length ? (
            <ul className="grid divide-y divide-[var(--line)] rounded-xl border border-[var(--line)]">
              {list.items.map((item) => (
                <HistoryRow
                  isDeleting={isDeleting}
                  isOpen={openId === item.correctionId}
                  item={item}
                  key={item.correctionId}
                  onBusyChange={setIsDeleting}
                  onGone={(result) => handleGone(item.correctionId, result)}
                  onToggle={() => {
                    setNotice(null);
                    setOpenId((current) =>
                      current === item.correctionId ? null : item.correctionId,
                    );
                  }}
                  session={session}
                  userId={userId}
                />
              ))}
            </ul>
          ) : list.items && !list.hasMore ? (
            <p className="text-sm text-[var(--muted)]">
              No corrections yet. Your next one will show up here.
            </p>
          ) : null}
          <LoadMore
            errorMessage="We couldn’t load your corrections."
            label="Show more corrections"
            list={list}
            loadingMessage="Loading your corrections..."
          />
        </div>
      </div>
    </PageSection>
  );
}

function HistoryRow({
  isDeleting,
  isOpen,
  item,
  onBusyChange,
  onGone,
  onToggle,
  session,
  userId,
}: {
  isDeleting: boolean;
  isOpen: boolean;
  item: CorrectionSummary;
  onBusyChange: (isBusy: boolean) => void;
  onGone: (result: string) => void;
  onToggle: () => void;
  session: AuthSession;
  userId: string;
}) {
  const panelId = `correction-${item.correctionId}`;
  const previewId = `${panelId}-preview`;

  return (
    <li className="p-4">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div className="min-w-0">
          <p
            className="line-clamp-2 text-sm font-bold break-words"
            id={previewId}
          >
            {item.preview}
          </p>
          <p className="mt-1 text-xs leading-5 text-[var(--muted)]">
            {formatDateTime(item.createdAt)} ·{" "}
            {item.inputType === "image_ocr" ? "Photo · " : ""}
            {item.mistakeCount
              ? countLabel(item.mistakeCount, "mistake", "mistakes")
              : "No mistakes"}
            {item.categories.length
              ? ` · ${item.categories.map((category) => LearningCategoryLabels[category]).join(", ")}`
              : ""}
          </p>
        </div>
        <button
          aria-controls={isOpen ? panelId : undefined}
          aria-describedby={previewId}
          aria-expanded={isOpen}
          className="button-secondary shrink-0"
          disabled={isDeleting}
          onClick={onToggle}
          type="button"
        >
          {isOpen ? "Close" : "View"}
        </button>
      </div>
      {isOpen ? (
        <div className="mt-4" id={panelId}>
          <CorrectionDetailPanel
            correctionId={item.correctionId}
            onBusyChange={onBusyChange}
            onGone={onGone}
            session={session}
            userId={userId}
          />
        </div>
      ) : null}
    </li>
  );
}
