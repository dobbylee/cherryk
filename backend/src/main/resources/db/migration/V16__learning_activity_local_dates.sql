-- ALTER TABLE blocks every request that reads or writes learning activity. Fail and roll
-- back instead of making them queue behind a long transaction.
SET LOCAL lock_timeout = '5s';

-- The learner's date when the activity happened and the time zone it was counted in. Both
-- stay NULL for rows from before this version and from an older image: those are read in
-- the learner's current time zone and get their date when the learner changes it.
ALTER TABLE learning_activities
    ADD COLUMN local_date date,
    ADD COLUMN time_zone text,
    ADD CONSTRAINT learning_activities_local_day_check
        CHECK ((local_date IS NULL) = (time_zone IS NULL));

CREATE INDEX learning_activities_user_local_date_idx ON learning_activities (user_id, local_date);
