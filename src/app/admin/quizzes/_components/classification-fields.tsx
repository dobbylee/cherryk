import {
  categoryOfDetailTag,
  hasErrorPattern,
  type DetailTag,
  type ErrorPattern,
} from "@/lib/contracts/detail-tags";
import { LearningCategories } from "@/lib/contracts/learning-categories";
import { LearningCategoryLabels } from "@/lib/learningCategoryLabels";
import {
  detailTagLabels,
  errorPatternLabels,
} from "../_lib/classification-labels";
import { Field } from "./field";

/** An unset option is listed only while no value is stored: the server cannot clear one. */
export function ClassificationFields({
  detailTag,
  detailTags,
  disabled = false,
  errorPattern,
  errorPatterns,
  idPrefix,
  onDetailTagChange,
  onErrorPatternChange,
  unsetDetailTag,
  unsetErrorPattern,
}: {
  detailTag: DetailTag | undefined;
  detailTags: readonly DetailTag[];
  disabled?: boolean;
  errorPattern: ErrorPattern | undefined;
  errorPatterns: readonly ErrorPattern[];
  idPrefix: string;
  onDetailTagChange: (detailTag: DetailTag | undefined) => void;
  onErrorPatternChange: (errorPattern: ErrorPattern | undefined) => void;
  unsetDetailTag: boolean;
  unsetErrorPattern: boolean;
}) {
  const patternApplies = !detailTag || hasErrorPattern(detailTag);

  return (
    <>
      <Field label="Detail tag" htmlFor={`${idPrefix}-detail-tag`}>
        <select
          className="form-control h-11 min-w-0 px-3 text-sm"
          disabled={disabled || (detailTags.length === 1 && !unsetDetailTag)}
          id={`${idPrefix}-detail-tag`}
          onChange={(event) =>
            onDetailTagChange((event.target.value as DetailTag) || undefined)
          }
          value={detailTag ?? ""}
        >
          {unsetDetailTag ? <option value="">Not set</option> : null}
          {LearningCategories.map((category) => {
            const options = detailTags.filter(
              (option) => categoryOfDetailTag(option) === category,
            );
            return options.length ? (
              <optgroup key={category} label={LearningCategoryLabels[category]}>
                {options.map((option) => (
                  <option key={option} value={option}>
                    {detailTagLabels[option]}
                  </option>
                ))}
              </optgroup>
            ) : null;
          })}
        </select>
      </Field>

      <Field label="Error pattern" htmlFor={`${idPrefix}-error-pattern`}>
        <select
          className="form-control h-11 min-w-0 px-3 text-sm"
          disabled={
            disabled ||
            !detailTag ||
            !patternApplies ||
            errorPatterns.length + (unsetErrorPattern ? 1 : 0) <= 1
          }
          id={`${idPrefix}-error-pattern`}
          onChange={(event) =>
            onErrorPatternChange(
              (event.target.value as ErrorPattern) || undefined,
            )
          }
          value={patternApplies ? (errorPattern ?? "") : ""}
        >
          {!patternApplies ? (
            <option value="">Not applicable</option>
          ) : unsetErrorPattern || !errorPattern ? (
            <option value="">Not set</option>
          ) : null}
          {errorPatterns.map((option) => (
            <option key={option} value={option}>
              {errorPatternLabels[option]}
            </option>
          ))}
        </select>
      </Field>
    </>
  );
}
