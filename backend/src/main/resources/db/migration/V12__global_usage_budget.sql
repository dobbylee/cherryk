-- Service-wide daily usage budget per feature, summed across all users.
-- Holds aggregate counts only: no user identifiers or content.
CREATE TABLE global_usage_counters (
    usage_date date NOT NULL,
    feature text NOT NULL,
    units bigint DEFAULT 0 NOT NULL,
    updated_at timestamp with time zone DEFAULT now() NOT NULL,
    CONSTRAINT global_usage_counters_date_feature_pk
        PRIMARY KEY (usage_date, feature),
    CONSTRAINT global_usage_counters_feature_not_blank_check
        CHECK (feature <> ''),
    CONSTRAINT global_usage_counters_units_non_negative_check
        CHECK (units >= 0)
);

-- Seed from existing per-user counters so the budget already reflects usage
-- recorded before this migration and later releases of those reservations can
-- decrement the global counter consistently.
INSERT INTO global_usage_counters (usage_date, feature, units, updated_at)
SELECT usage_date, feature, sum(units), max(updated_at)
FROM usage_counters
GROUP BY usage_date, feature;
