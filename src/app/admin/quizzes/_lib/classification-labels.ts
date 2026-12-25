import type { DetailTag, ErrorPattern } from "@/lib/contracts/detail-tags";

export const detailTagLabels: Record<DetailTag, string> = {
  particle_subject: "Subject particle (이/가, 께서)",
  particle_topic: "Topic particle (은/는)",
  particle_object: "Object particle (을/를)",
  particle_location: "Location particle (에, 에서, 로, 에게)",
  particle_other: "Other particle (도, 만, 의, 부터)",
  ending_tense: "Tense ending (았/었, 겠)",
  ending_connective: "Connective ending (-고, -아서)",
  ending_final: "Sentence-final ending",
  ending_adnominal: "Noun-modifying ending (-는, -(으)ㄴ)",
  conjugation_form: "Conjugated form (incl. irregular)",
  word_meaning: "Word meaning",
  word_collocation: "Collocation",
  spelling: "Spelling",
  spacing: "Spacing",
  word_order: "Word order",
  honorific_subject: "Subject honorific (-(으)시-)",
  speech_level: "Speech level",
  naturalness: "Naturalness",
};

export const errorPatternLabels: Record<ErrorPattern, string> = {
  omission: "Omission",
  addition: "Addition",
  substitution: "Substitution",
  misformation: "Misformation",
};
