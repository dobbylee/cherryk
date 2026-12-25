import { z } from "zod";

export const LearningCategories = [
  "particles",
  "verb_endings",
  "word_choice",
  "spelling_spacing",
  "sentence_structure",
  "politeness_style",
] as const;

export const LearningCategorySchema = z.enum(LearningCategories);

export type LearningCategory = z.infer<typeof LearningCategorySchema>;
