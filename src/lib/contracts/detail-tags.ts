import { z } from "zod";
import type { GrammarTag } from "./grammar-tags";
import type { LearningCategory } from "./learning-categories";

// Admin contracts only. Learner responses never contain these values.
export const DetailTags = [
  "particle_subject",
  "particle_topic",
  "particle_object",
  "particle_location",
  "particle_other",
  "ending_tense",
  "ending_connective",
  "ending_final",
  "ending_adnominal",
  "conjugation_form",
  "word_meaning",
  "word_collocation",
  "spelling",
  "spacing",
  "word_order",
  "honorific_subject",
  "speech_level",
  "naturalness",
] as const;

export const ErrorPatterns = [
  "omission",
  "addition",
  "substitution",
  "misformation",
] as const;

export const DetailTagSchema = z.enum(DetailTags);
export const ErrorPatternSchema = z.enum(ErrorPatterns);

export type DetailTag = z.infer<typeof DetailTagSchema>;
export type ErrorPattern = z.infer<typeof ErrorPatternSchema>;

const detailTagDefinitions: Record<
  DetailTag,
  { category: LearningCategory; tag: GrammarTag }
> = {
  particle_subject: { category: "particles", tag: "particle_subject" },
  particle_topic: { category: "particles", tag: "particle_topic" },
  particle_object: { category: "particles", tag: "particle_object" },
  particle_location: { category: "particles", tag: "particle_location" },
  particle_other: { category: "particles", tag: "particle_topic" },
  ending_tense: { category: "verb_endings", tag: "verb_conjugation" },
  ending_connective: { category: "verb_endings", tag: "verb_conjugation" },
  ending_final: { category: "verb_endings", tag: "verb_conjugation" },
  ending_adnominal: { category: "verb_endings", tag: "verb_conjugation" },
  conjugation_form: { category: "verb_endings", tag: "verb_conjugation" },
  word_meaning: { category: "word_choice", tag: "word_choice" },
  word_collocation: { category: "word_choice", tag: "word_choice" },
  spelling: { category: "spelling_spacing", tag: "word_choice" },
  spacing: { category: "spelling_spacing", tag: "spacing" },
  word_order: { category: "sentence_structure", tag: "sentence_order" },
  honorific_subject: { category: "politeness_style", tag: "honorific" },
  speech_level: { category: "politeness_style", tag: "honorific" },
  naturalness: { category: "politeness_style", tag: "unnatural" },
};

export function categoryOfDetailTag(detailTag: DetailTag): LearningCategory {
  return detailTagDefinitions[detailTag].category;
}

/** The v1 tag that the server stores with this classification. */
export function legacyTagOf(
  detailTag: DetailTag,
  errorPattern?: ErrorPattern,
): GrammarTag {
  const { category, tag } = detailTagDefinitions[detailTag];
  return category === "word_choice" && errorPattern === "omission"
    ? "missing_word"
    : tag;
}

/** The four patterns do not describe spacing, word order, or naturalness. */
export function hasErrorPattern(detailTag: DetailTag): boolean {
  return !["spacing", "word_order", "naturalness"].includes(detailTag);
}
