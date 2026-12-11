-- B02-04: internal record of every Small and Large attempt, including superseded attempts and results that
-- arrive after the Monday 09:00 KST publication cutoff. A terminal result is written once and never replaced.

ALTER TABLE evaluation_batch_small_attempt
    ADD COLUMN status text,
    ADD COLUMN result jsonb,
    ADD COLUMN error jsonb,
    ADD COLUMN review_reason text,
    ADD COLUMN recorded_at timestamptz,
    ADD CONSTRAINT small_attempt_terminal CHECK (
        (status IS NULL AND result IS NULL AND error IS NULL AND review_reason IS NULL AND recorded_at IS NULL)
        OR (status = 'COMPLETED' AND result IS NOT NULL AND error IS NULL AND recorded_at IS NOT NULL)
        OR (status = 'FAILED' AND result IS NULL AND error IS NOT NULL AND review_reason IS NULL AND recorded_at IS NOT NULL));

ALTER TABLE evaluation_batch_selection
    ADD COLUMN request jsonb,
    ADD COLUMN began_at timestamptz,
    ADD COLUMN status text,
    ADD COLUMN result jsonb,
    ADD COLUMN error jsonb,
    ADD COLUMN recorded_at timestamptz,
    ADD CONSTRAINT selection_terminal CHECK (
        (status IS NULL AND result IS NULL AND error IS NULL AND recorded_at IS NULL)
        OR (status = 'COMPLETED' AND result IS NOT NULL AND error IS NULL AND recorded_at IS NOT NULL)
        OR (status = 'FAILED' AND result IS NULL AND error IS NOT NULL AND recorded_at IS NOT NULL));
