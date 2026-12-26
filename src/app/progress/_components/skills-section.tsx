import {
  PageSection,
  SectionError,
  SectionLoading,
} from "@/app/_components/page-section";
import type { LearningSkill, SkillState } from "@/lib/contracts/learning";
import { LearningCategoryLabels } from "@/lib/learningCategoryLabels";
import type { useSectionData } from "../_hooks/use-section-data";
import { SkillMap } from "./skill-map";

const stateLabels: Record<SkillState, string> = {
  not_enough_data: "Not enough data",
  needs_work: "Needs work",
  improving: "Improving",
  strong: "Strong",
};

const stateStyles: Record<SkillState, string> = {
  not_enough_data: "text-[var(--muted)]",
  needs_work: "text-[var(--warm)]",
  improving: "text-[var(--accent-strong)]",
  strong: "text-[var(--success)]",
};

export function SkillsSection({
  skills,
}: {
  skills: ReturnType<typeof useSectionData<{ skills: LearningSkill[] }>>;
}) {
  return (
    <PageSection
      description="How often you were right in your last 10 results of each area: your latest answer to each quiz and mistakes in corrections. What you wrote correctly isn’t counted."
      id="skills-title"
      isCompact
      title="Strengths and weak spots"
    >
      {skills.data ? (
        <div className="my-auto grid items-center gap-x-6 gap-y-3 sm:grid-cols-[minmax(0,3fr)_minmax(0,2fr)]">
          <SkillMap skills={skills.data.skills} />
          <ul className="grid grid-cols-2 gap-x-4 gap-y-2.5 sm:grid-cols-1">
            {skills.data.skills.map(
              ({ category, correctCount, evidenceCount, state }) => (
                <li className="min-w-0 text-xs leading-5" key={category}>
                  <p className="font-bold text-[var(--foreground)]">
                    {LearningCategoryLabels[category]}
                  </p>
                  <p className="text-[var(--muted)]">
                    <span className={`font-semibold ${stateStyles[state]}`}>
                      {stateLabels[state]}
                    </span>
                    {evidenceCount
                      ? ` · ${correctCount} of ${evidenceCount}`
                      : ""}
                  </p>
                </li>
              ),
            )}
          </ul>
        </div>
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
