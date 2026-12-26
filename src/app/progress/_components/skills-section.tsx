import { useCallback, useState } from "react";
import {
  PageSection,
  SectionError,
  SectionLoading,
} from "@/app/_components/page-section";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { fetchLearningMistakes } from "@/lib/api/learning";
import type { LearningSkill, SkillState } from "@/lib/contracts/learning";
import type { LearningCategory } from "@/lib/contracts/learning-categories";
import { formatDate } from "@/lib/formatTime";
import { LearningCategoryLabels } from "@/lib/learningCategoryLabels";
import { countLabel } from "../_lib/activity-calendar";
import { usePagedList } from "../_hooks/use-paged-list";
import type { useSectionData } from "../_hooks/use-section-data";
import { LoadMore } from "./load-more";
import { MistakeNote } from "./mistake-note";

const stateLabels: Record<SkillState, string> = {
  not_enough_data: "Not enough data yet",
  needs_work: "Needs work",
  improving: "Improving",
  strong: "Strong",
};

const stateStyles: Record<SkillState, string> = {
  not_enough_data:
    "border-[var(--line)] bg-[var(--panel-soft)] text-[var(--muted)]",
  needs_work: "border-transparent bg-[var(--warm-soft)] text-[var(--warm)]",
  improving:
    "border-transparent bg-[var(--accent-soft)] text-[var(--accent-strong)]",
  strong: "border-transparent bg-[var(--success-bg)] text-[var(--success)]",
};

export function SkillsSection({
  session,
  skills,
  userId,
}: {
  session: AuthSession;
  skills: ReturnType<
    typeof useSectionData<{
      skills: LearningSkill[];
    }>
  >;
  userId: string;
}) {
  const [openCategory, setOpenCategory] = useState<LearningCategory | null>(
    null,
  );

  return (
    <PageSection
      description="Based on your last 10 results in each area: your latest answer to each quiz, and corrections with a mistake. What you wrote correctly isn’t counted."
      id="skills-title"
      title="Strengths and weak spots"
    >
      {skills.data ? (
        <ul className="grid divide-y divide-[var(--line)] rounded-xl border border-[var(--line)]">
          {skills.data.skills.map((skill) => (
            <SkillRow
              isOpen={openCategory === skill.category}
              key={skill.category}
              onToggle={() =>
                setOpenCategory((current) =>
                  current === skill.category ? null : skill.category,
                )
              }
              session={session}
              skill={skill}
              userId={userId}
            />
          ))}
        </ul>
      ) : skills.error ? (
        <SectionError
          message="We couldn’t load your strengths and weak spots."
          onRetry={skills.reload}
        />
      ) : (
        <SectionLoading message="Loading your strengths and weak spots..." />
      )}
    </PageSection>
  );
}

function SkillRow({
  isOpen,
  onToggle,
  session,
  skill,
  userId,
}: {
  isOpen: boolean;
  onToggle: () => void;
  session: AuthSession;
  skill: LearningSkill;
  userId: string;
}) {
  const {
    category,
    correctCount,
    evidenceCount,
    lastEvidenceAt,
    state,
    writingCount,
  } = skill;
  const label = LearningCategoryLabels[category];
  const panelId = `mistakes-${category}`;

  return (
    <li className="p-4">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
        <div className="min-w-0">
          <p className="flex flex-wrap items-center gap-2 text-sm font-bold">
            {label}
            <span
              className={`rounded-full border px-2.5 py-0.5 text-xs font-semibold ${stateStyles[state]}`}
            >
              {stateLabels[state]}
            </span>
          </p>
          <p className="mt-1 text-xs leading-5 text-[var(--muted)]">
            {evidenceCount === 0
              ? "No results yet"
              : `${correctCount} of ${evidenceCount} correct`}
            {writingCount > 0
              ? ` · Mistakes in ${countLabel(writingCount, "correction", "corrections")}`
              : ""}
          </p>
        </div>
        {writingCount > 0 ? (
          <button
            aria-controls={isOpen ? panelId : undefined}
            aria-expanded={isOpen}
            aria-label={`${isOpen ? "Hide" : "See"} mistakes in ${label}`}
            className="button-secondary shrink-0"
            onClick={onToggle}
            type="button"
          >
            {isOpen ? "Hide mistakes" : "See mistakes"}
          </button>
        ) : null}
      </div>
      {isOpen && writingCount > 0 ? (
        <div className="mt-4" id={panelId}>
          <MistakeList
            category={category}
            // Either changes when a correction was deleted or added.
            key={`${writingCount} ${lastEvidenceAt}`}
            session={session}
            userId={userId}
          />
        </div>
      ) : null}
    </li>
  );
}

function MistakeList({
  category,
  session,
  userId,
}: {
  category: LearningCategory;
  session: AuthSession;
  userId: string;
}) {
  const fetchPage = useCallback(
    (cursor: string | null) => fetchLearningMistakes(category, cursor),
    [category],
  );
  const list = usePagedList(userId, session, fetchPage, {
    opensLater: true,
  });

  return (
    <div className="grid gap-3">
      {list.items ? (
        <ul className="grid gap-3">
          {list.items.map((mistake) => (
            <li key={mistake.mistakeId}>
              <MistakeNote
                caption={formatDate(mistake.createdAt)}
                mistake={mistake}
              />
            </li>
          ))}
        </ul>
      ) : null}
      <LoadMore
        errorMessage="We couldn’t load these mistakes."
        label="Show more mistakes"
        list={list}
        loadingMessage="Loading mistakes..."
      />
    </div>
  );
}
