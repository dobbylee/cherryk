import {
  LearningCalendarResponseSchema,
  LearningMistakesResponseSchema,
  LearningRhythmResponseSchema,
  LearningSkillsResponseSchema,
} from "@/lib/contracts/learning";
import type { LearningCategory } from "@/lib/contracts/learning-categories";
import { fetchJson } from "./client";

export function fetchLearningRhythm(timeZone: string, signal?: AbortSignal) {
  const query = new URLSearchParams({ timeZone });
  return fetchJson(
    `/api/v1/learning/rhythm?${query}`,
    LearningRhythmResponseSchema,
    {
      cache: "no-store",
      signal,
    },
  );
}

export function fetchLearningSkills() {
  return fetchJson("/api/v1/learning/skills", LearningSkillsResponseSchema, {
    cache: "no-store",
  });
}

export function fetchLearningCalendar() {
  return fetchJson(
    "/api/v1/learning/calendar",
    LearningCalendarResponseSchema,
    { cache: "no-store" },
  );
}

export function fetchLearningMistakes(
  category: LearningCategory,
  cursor: string | null,
) {
  const query = new URLSearchParams({ category });
  if (cursor) query.set("cursor", cursor);
  return fetchJson(
    `/api/v1/learning/mistakes?${query}`,
    LearningMistakesResponseSchema,
    { cache: "no-store" },
  );
}
