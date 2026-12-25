-- Fills learning data that an image older than V13 wrote after V13 was applied.
-- Flyway does not run V13 again, so run this after redeploying the newer image:
--   psql -v ON_ERROR_STOP=1 -f reconcile-learning.sql
-- It changes Production data and needs explicit approval. See "Learning
-- classification" in backend/README.md. Running it again changes nothing.
--
-- The mapping is the same as in V13__learning_classification.sql.
-- LearningClassificationMigrationTest compares the two.

-- Rows committed while this runs are outside the snapshot; a later run covers them.
-- A concurrent edit of the same row aborts everything; run it again.
BEGIN ISOLATION LEVEL REPEATABLE READ;
SET LOCAL client_encoding = 'UTF8';

CREATE TEMPORARY TABLE legacy_tag_classification (
    tag text PRIMARY KEY,
    category_code text NOT NULL,
    detail_tag text
) ON COMMIT DROP;

INSERT INTO legacy_tag_classification (tag, category_code, detail_tag)
VALUES
    ('particle_subject', 'particles', 'particle_subject'),
    ('particle_topic', 'particles', 'particle_topic'),
    ('particle_object', 'particles', 'particle_object'),
    ('particle_location', 'particles', 'particle_location'),
    ('spacing', 'spelling_spacing', 'spacing'),
    ('sentence_order', 'sentence_structure', 'word_order'),
    ('unnatural', 'politeness_style', 'naturalness'),
    ('word_choice', 'word_choice', NULL),
    ('missing_word', 'word_choice', NULL),
    ('verb_conjugation', 'verb_endings', NULL),
    ('honorific', 'politeness_style', NULL);

CREATE TEMPORARY TABLE particle_forms (
    form text PRIMARY KEY,
    detail_tag text NOT NULL
) ON COMMIT DROP;

INSERT INTO particle_forms (form, detail_tag)
VALUES
    ('이', 'particle_subject'),
    ('가', 'particle_subject'),
    ('께서', 'particle_subject'),
    ('은', 'particle_topic'),
    ('는', 'particle_topic'),
    ('을', 'particle_object'),
    ('를', 'particle_object'),
    ('에', 'particle_location'),
    ('에서', 'particle_location'),
    ('로', 'particle_location'),
    ('으로', 'particle_location'),
    ('에게', 'particle_location'),
    ('한테', 'particle_location'),
    ('께', 'particle_location'),
    ('도', 'particle_other'),
    ('만', 'particle_other'),
    ('의', 'particle_other'),
    ('와', 'particle_other'),
    ('과', 'particle_other'),
    ('하고', 'particle_other'),
    ('부터', 'particle_other'),
    ('까지', 'particle_other');

-- starts_with() instead of LIKE: learner text may contain % or _.
-- added_part and removed_part are NULL when one side does not extend the other.
WITH mistake_changes AS (
    SELECT
        id,
        tag,
        original_part,
        corrected_part,
        CASE WHEN starts_with(corrected_part, original_part)
            THEN substr(corrected_part, char_length(original_part) + 1)
        END AS added_part,
        CASE WHEN starts_with(original_part, corrected_part)
            THEN substr(original_part, char_length(corrected_part) + 1)
        END AS removed_part
    FROM correction_mistakes
    WHERE category_code IS NULL
), classified AS (
    SELECT
        change.id,
        CASE WHEN missing_particle.form IS NOT NULL THEN 'particles'
            ELSE legacy.category_code
        END AS category_code,
        COALESCE(missing_particle.detail_tag, legacy.detail_tag) AS detail_tag,
        CASE
            WHEN change.tag IN ('spacing', 'sentence_order', 'unnatural') THEN NULL
            WHEN change.tag = 'missing_word' THEN 'omission'
            WHEN change.original_part IS NULL OR change.corrected_part IS NULL THEN NULL
            WHEN change.original_part = '' AND change.corrected_part <> '' THEN 'omission'
            WHEN change.corrected_part = '' AND change.original_part <> '' THEN 'addition'
            WHEN starts_with(change.tag, 'particle_')
                AND change.added_part IN (SELECT form FROM particle_forms) THEN 'omission'
            WHEN starts_with(change.tag, 'particle_')
                AND change.removed_part IN (SELECT form FROM particle_forms) THEN 'addition'
        END AS error_pattern
    FROM mistake_changes change
    JOIN legacy_tag_classification legacy ON legacy.tag = change.tag
    LEFT JOIN particle_forms missing_particle
      ON change.tag = 'missing_word'
     AND missing_particle.form = change.added_part
)
UPDATE correction_mistakes mistake
SET category_code = classified.category_code,
    detail_tag = classified.detail_tag,
    error_pattern = classified.error_pattern
FROM classified
WHERE mistake.id = classified.id;

-- The previous image can change a draft's tag without knowing its classification.
-- Collect every quiz whose stored classification no longer fits its tag.
CREATE TEMPORARY TABLE mismatched_quizzes ON COMMIT DROP AS
SELECT question.id
FROM quiz_questions question
JOIN legacy_tag_classification legacy ON legacy.tag = question.tag
WHERE question.category_code IS NOT NULL
  AND CASE
        WHEN question.detail_tag IS NULL THEN
            legacy.detail_tag IS NOT NULL
            OR question.category_code <> legacy.category_code
            OR (question.error_pattern IS NOT DISTINCT FROM 'omission')
                <> (question.tag = 'missing_word')
        WHEN question.tag = 'missing_word' THEN
            question.error_pattern IS DISTINCT FROM 'omission'
            OR question.category_code NOT IN ('particles', 'word_choice')
        ELSE question.tag <> CASE
            WHEN question.category_code = 'word_choice'
                AND question.error_pattern = 'omission' THEN 'missing_word'
            WHEN question.category_code = 'word_choice' THEN 'word_choice'
            WHEN question.category_code = 'verb_endings' THEN 'verb_conjugation'
            WHEN question.detail_tag = 'particle_other' THEN 'particle_topic'
            WHEN question.detail_tag = 'spelling' THEN 'word_choice'
            WHEN question.detail_tag = 'word_order' THEN 'sentence_order'
            WHEN question.detail_tag IN ('honorific_subject', 'speech_level') THEN 'honorific'
            WHEN question.detail_tag = 'naturalness' THEN 'unnatural'
            ELSE question.detail_tag
        END
      END;

-- Only drafts are mapped again from their tag. Approved, retired, and rejected
-- quizzes keep the classification they have. updated_at stays unchanged.
WITH classified AS (
    SELECT
        question.id,
        CASE WHEN missing_particle.form IS NOT NULL THEN 'particles'
            ELSE legacy.category_code
        END AS category_code,
        CASE WHEN question.quiz_type = 'vocabulary' THEN 'word_meaning'
            ELSE COALESCE(missing_particle.detail_tag, legacy.detail_tag)
        END AS detail_tag,
        CASE WHEN question.tag = 'missing_word' THEN 'omission' END AS error_pattern
    FROM quiz_questions question
    JOIN legacy_tag_classification legacy ON legacy.tag = question.tag
    LEFT JOIN quiz_choices correct_choice
      ON question.tag = 'missing_word'
     AND correct_choice.quiz_question_id = question.id
     AND correct_choice.is_correct
    LEFT JOIN particle_forms missing_particle
      ON missing_particle.form = correct_choice.choice_text
    WHERE question.category_code IS NULL
       OR (
            question.status = 'draft'
            AND question.id IN (SELECT id FROM mismatched_quizzes)
       )
)
UPDATE quiz_questions question
SET category_code = classified.category_code,
    detail_tag = classified.detail_tag,
    error_pattern = classified.error_pattern
FROM classified
WHERE question.id = classified.id;

-- Report what this script must not repair: ids and codes only, never quiz content.
SELECT question.id AS mismatched_quiz_id,
    question.status,
    question.tag,
    question.category_code,
    question.detail_tag,
    question.error_pattern
FROM quiz_questions question
JOIN mismatched_quizzes USING (id)
WHERE question.status <> 'draft'
ORDER BY question.id;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM correction_mistakes WHERE category_code IS NULL)
        OR EXISTS (SELECT 1 FROM quiz_questions WHERE category_code IS NULL)
    THEN
        RAISE EXCEPTION
            'Every correction mistake and quiz must have a learning category';
    END IF;
END
$$;

COMMIT;
