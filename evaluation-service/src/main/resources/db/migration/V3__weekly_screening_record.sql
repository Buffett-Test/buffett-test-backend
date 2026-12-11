-- B02-02: pre-screening result (selected companies, exclusions, shortfall) kept with the weekly plan
ALTER TABLE evaluation_weekly_plan ADD COLUMN screening jsonb;
