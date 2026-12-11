CREATE TABLE evaluation_weekly_plan (
    batch_id text PRIMARY KEY REFERENCES evaluation_batch (batch_id),
    scheduled_at timestamptz NOT NULL UNIQUE,
    company_ids jsonb NOT NULL,
    claimed_at timestamptz
);
