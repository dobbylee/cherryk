import {
  categoryOfDetailTag,
  DetailTags,
  ErrorPatterns,
  hasErrorPattern,
  legacyTagOf,
  type DetailTag,
  type ErrorPattern,
} from "@/lib/contracts/detail-tags";
import type { AdminUnclassifiedQuiz } from "@/lib/contracts/quiz";

/** Detail tags the server can accept: they keep the approved tag and category. */
export function detailTagOptions(quiz: AdminUnclassifiedQuiz): DetailTag[] {
  if (quiz.quizType === "vocabulary") {
    return ["word_meaning"];
  }
  return DetailTags.filter(
    (detailTag) =>
      categoryOfDetailTag(detailTag) === quiz.category &&
      (legacyTagOf(detailTag, quiz.errorPattern) === quiz.tag ||
        (!quiz.errorPattern &&
          errorPatternOptions(quiz, detailTag).length > 0)),
  );
}

export function errorPatternOptions(
  quiz: AdminUnclassifiedQuiz,
  detailTag: DetailTag,
): ErrorPattern[] {
  if (quiz.errorPattern) {
    return [quiz.errorPattern];
  }
  if (!hasErrorPattern(detailTag)) {
    return [];
  }
  return ErrorPatterns.filter(
    (pattern) => legacyTagOf(detailTag, pattern) === quiz.tag,
  );
}

/** Whether the approved tag allows this detail tag without an error pattern. */
export function errorPatternIsOptional(
  quiz: AdminUnclassifiedQuiz,
  detailTag: DetailTag,
): boolean {
  return !quiz.errorPattern && legacyTagOf(detailTag) === quiz.tag;
}
