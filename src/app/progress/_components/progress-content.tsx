import { AppHeader } from "@/app/_components/app-header";
import { SessionMessage } from "@/app/_components/session-message";
import type { AuthSession } from "@/app/_hooks/use-auth-session";
import { fetchLearningCalendar, fetchLearningSkills } from "@/lib/api/learning";
import type { AuthUser } from "@/lib/contracts/auth";
import { useSectionData } from "../_hooks/use-section-data";
import { CalendarSection } from "./calendar-section";
import { HistorySection } from "./history-section";
import { SkillsSection } from "./skills-section";

/** Mount with the user id as key: nothing here may carry over to another account. */
export function ProgressContent({
  onLogout,
  session,
  user,
}: {
  onLogout: () => void;
  session: AuthSession;
  user: AuthUser;
}) {
  const skills = useSectionData(user.id, session, fetchLearningSkills);
  const calendar = useSectionData(user.id, session, fetchLearningCalendar);

  // Both are calculated from the corrections that are left.
  function handleCorrectionDeleted() {
    skills.reload();
    calendar.reload();
  }

  return (
    <main className="app-shell">
      <div className="app-container flex max-w-5xl flex-col gap-5 sm:gap-6">
        <AppHeader
          authBusy={session.status === "loading"}
          onLogout={onLogout}
          user={user}
        />

        <div className="pt-1">
          <p className="section-eyebrow">Your learning</p>
          <h1 className="page-title mt-2">Progress</h1>
        </div>

        {session.message ? (
          <SessionMessage
            message={session.message}
            tone={session.messageTone}
          />
        ) : null}

        <SkillsSection session={session} skills={skills} userId={user.id} />
        <CalendarSection calendar={calendar} />
        <HistorySection
          onDeleted={handleCorrectionDeleted}
          session={session}
          userId={user.id}
        />
      </div>
    </main>
  );
}
