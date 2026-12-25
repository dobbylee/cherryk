-- Codes only: display text lives in the frontend. Codes and order match the
-- LearningCategory and DetailTag enums.
CREATE TABLE learning_categories (
    code text PRIMARY KEY,
    sort_order smallint NOT NULL,
    CONSTRAINT learning_categories_sort_order_unique UNIQUE (sort_order)
);

CREATE TABLE learning_detail_tags (
    code text PRIMARY KEY,
    category_code text NOT NULL,
    sort_order smallint NOT NULL,
    CONSTRAINT learning_detail_tags_category_code_fk
        FOREIGN KEY (category_code) REFERENCES learning_categories (code),
    CONSTRAINT learning_detail_tags_sort_order_unique UNIQUE (sort_order),
    CONSTRAINT learning_detail_tags_category_code_unique UNIQUE (category_code, code)
);

INSERT INTO learning_categories (code, sort_order)
VALUES
    ('particles', 1),
    ('verb_endings', 2),
    ('word_choice', 3),
    ('spelling_spacing', 4),
    ('sentence_structure', 5),
    ('politeness_style', 6);

INSERT INTO learning_detail_tags (code, category_code, sort_order)
VALUES
    ('particle_subject', 'particles', 1),
    ('particle_topic', 'particles', 2),
    ('particle_object', 'particles', 3),
    ('particle_location', 'particles', 4),
    ('particle_other', 'particles', 5),
    ('ending_tense', 'verb_endings', 6),
    ('ending_connective', 'verb_endings', 7),
    ('ending_final', 'verb_endings', 8),
    ('ending_adnominal', 'verb_endings', 9),
    ('conjugation_form', 'verb_endings', 10),
    ('word_meaning', 'word_choice', 11),
    ('word_collocation', 'word_choice', 12),
    ('spelling', 'spelling_spacing', 13),
    ('spacing', 'spelling_spacing', 14),
    ('word_order', 'sentence_structure', 15),
    ('honorific_subject', 'politeness_style', 16),
    ('speech_level', 'politeness_style', 17),
    ('naturalness', 'politeness_style', 18);

-- Every new column stays nullable: the previous image inserts rows without them.
-- The composite foreign key is MATCH SIMPLE and skips rows with a NULL, so a
-- separate check keeps a detail tag from being stored without its category.
ALTER TABLE correction_mistakes
    ADD COLUMN category_code text,
    ADD COLUMN detail_tag text,
    ADD COLUMN error_pattern text,
    ADD CONSTRAINT correction_mistakes_category_code_fk
        FOREIGN KEY (category_code) REFERENCES learning_categories (code),
    ADD CONSTRAINT correction_mistakes_detail_tag_fk
        FOREIGN KEY (category_code, detail_tag)
        REFERENCES learning_detail_tags (category_code, code),
    ADD CONSTRAINT correction_mistakes_detail_requires_category_check
        CHECK (detail_tag IS NULL OR category_code IS NOT NULL),
    ADD CONSTRAINT correction_mistakes_error_pattern_check
        CHECK (error_pattern IN ('omission', 'addition', 'substitution', 'misformation'));

ALTER TABLE quiz_questions
    ADD COLUMN category_code text,
    ADD COLUMN detail_tag text,
    ADD COLUMN error_pattern text,
    ADD CONSTRAINT quiz_questions_category_code_fk
        FOREIGN KEY (category_code) REFERENCES learning_categories (code),
    ADD CONSTRAINT quiz_questions_detail_tag_fk
        FOREIGN KEY (category_code, detail_tag)
        REFERENCES learning_detail_tags (category_code, code),
    ADD CONSTRAINT quiz_questions_detail_requires_category_check
        CHECK (detail_tag IS NULL OR category_code IS NOT NULL),
    ADD CONSTRAINT quiz_questions_error_pattern_check
        CHECK (error_pattern IN ('omission', 'addition', 'substitution', 'misformation')),
    ADD CONSTRAINT quiz_questions_vocabulary_detail_tag_check
        CHECK (quiz_type <> 'vocabulary' OR detail_tag IS NULL OR detail_tag = 'word_meaning');

-- The mapping below is repeated in ops/reconcile-learning.sql, which must give the
-- same result. LearningClassificationMigrationTest compares the two.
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

-- updated_at stays: a classification is metadata, not a content edit.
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
)
UPDATE quiz_questions question
SET category_code = classified.category_code,
    detail_tag = classified.detail_tag,
    error_pattern = classified.error_pattern
FROM classified
WHERE question.id = classified.id;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM correction_mistakes WHERE category_code IS NULL)
        OR EXISTS (SELECT 1 FROM quiz_questions WHERE category_code IS NULL)
    THEN
        RAISE EXCEPTION
            'Every existing correction mistake and quiz must have a learning category';
    END IF;
END
$$;

CREATE INDEX corrections_user_created_idx
    ON corrections (user_id, created_at DESC, id DESC);

CREATE INDEX correction_mistakes_correction_idx
    ON correction_mistakes (correction_id);
