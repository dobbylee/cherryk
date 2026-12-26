import {
  LearningCalendarResponseSchema,
  LearningRhythmResponseSchema,
  LearningSkillsResponseSchema,
} from "@/lib/contracts/learning";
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
