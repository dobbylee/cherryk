-- ALTER TABLE blocks every request that reads users. Fail and roll back instead of
-- making them queue behind a long transaction.
SET LOCAL lock_timeout = '5s';

-- Both stay NULL until the learner answers onboarding. Never backfill them.
ALTER TABLE users
    ADD COLUMN time_zone text,
    ADD COLUMN age_confirmed_at timestamp with time zone,
    ADD CONSTRAINT users_time_zone_check CHECK (btrim(time_zone) <> '');
