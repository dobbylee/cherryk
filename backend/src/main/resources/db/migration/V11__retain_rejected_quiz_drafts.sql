ALTER TABLE quiz_questions
    DROP CONSTRAINT quiz_questions_status_check,
    ADD CONSTRAINT quiz_questions_status_check
        CHECK (status IN ('draft', 'approved', 'retired', 'rejected')),
    ADD COLUMN rejected_at timestamptz,
    ADD COLUMN rejection_reason text,
    ADD CONSTRAINT quiz_questions_rejection_reason_check
        CHECK (
            rejection_reason IS NULL
            OR rejection_reason IN (
                'wrong_answer',
                'multiple_correct',
                'unnatural',
                'duplicate',
                'level_mismatch',
                'off_target',
                'other'
            )
        ),
    ADD CONSTRAINT quiz_questions_rejection_state_check
        CHECK (
            (status = 'rejected' AND rejected_at IS NOT NULL)
            OR (status <> 'rejected' AND rejected_at IS NULL AND rejection_reason IS NULL)
        );
