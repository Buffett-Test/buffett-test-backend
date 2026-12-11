-- B03-02: the evaluation service's own check of a completed Large result. The publication flags it recomputes and
-- the issues that made them false are stored once, with the result, and never rewritten. A result recorded before
-- this check has no flags and is not publishable.
ALTER TABLE evaluation_batch_selection
    ADD COLUMN publishable boolean,
    ADD COLUMN normal_zero_candidates boolean,
    ADD COLUMN verification_issues jsonb,
    ADD CONSTRAINT selection_verification CHECK (
        (publishable IS NULL AND normal_zero_candidates IS NULL AND verification_issues IS NULL)
        OR (status IS NOT DISTINCT FROM 'COMPLETED' AND publishable IS NOT NULL AND normal_zero_candidates IS NOT NULL
            AND jsonb_typeof(verification_issues) = 'array')),
    ADD CONSTRAINT selection_verification_flags CHECK (
        NOT (publishable AND normal_zero_candidates)
        AND (NOT (publishable OR normal_zero_candidates) OR jsonb_array_length(verification_issues) = 0));

-- V5 allowed these outcome columns while the status was still unset, because a CHECK whose expression is NULL passes.
ALTER TABLE evaluation_batch_selection
    DROP CONSTRAINT selection_outcome,
    ADD CONSTRAINT selection_outcome CHECK (
        (completion IS NULL AND batch_result IS NULL AND outcome_issue IS NULL)
        OR status IS NOT DISTINCT FROM 'COMPLETED');
ALTER TABLE evaluation_batch_small_attempt
    DROP CONSTRAINT small_attempt_comparability,
    ADD CONSTRAINT small_attempt_comparability CHECK (
        (comparability_status IS NULL AND time_status IS NULL) OR status IS NOT DISTINCT FROM 'COMPLETED');

CREATE OR REPLACE FUNCTION evaluation_record_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    changed boolean;
BEGIN
    IF TG_TABLE_NAME = 'evaluation_batch' THEN
        changed := (NEW.batch_id, NEW.as_of, NEW.price_date, NEW.conditions)
            IS DISTINCT FROM (OLD.batch_id, OLD.as_of, OLD.price_date, OLD.conditions);
    ELSIF TG_TABLE_NAME = 'evaluation_batch_target' THEN
        changed := (NEW.batch_id, NEW.company_id, NEW.snapshot_id)
            IS DISTINCT FROM (OLD.batch_id, OLD.company_id, OLD.snapshot_id);
    ELSIF TG_TABLE_NAME = 'evaluation_batch_small_attempt' THEN
        changed := (NEW.batch_id, NEW.company_id, NEW.evaluation_id, NEW.snapshot_id)
                IS DISTINCT FROM (OLD.batch_id, OLD.company_id, OLD.evaluation_id, OLD.snapshot_id)
            OR (OLD.job_id IS NOT NULL AND NEW.job_id IS DISTINCT FROM OLD.job_id)
            OR (OLD.status IS NOT NULL AND (NEW.status, NEW.result, NEW.error, NEW.review_reason, NEW.recorded_at,
                                            NEW.comparability_status, NEW.time_status)
                IS DISTINCT FROM (OLD.status, OLD.result, OLD.error, OLD.review_reason, OLD.recorded_at,
                                  OLD.comparability_status, OLD.time_status));
    ELSIF TG_TABLE_NAME = 'evaluation_batch_selection' THEN
        changed := (NEW.batch_id, NEW.selection_id, NEW.request_hash)
                IS DISTINCT FROM (OLD.batch_id, OLD.selection_id, OLD.request_hash)
            OR (OLD.request IS NOT NULL AND NEW.request IS DISTINCT FROM OLD.request)
            OR (OLD.began_at IS NOT NULL AND NEW.began_at IS DISTINCT FROM OLD.began_at)
            OR (OLD.job_id IS NOT NULL AND NEW.job_id IS DISTINCT FROM OLD.job_id)
            OR (OLD.status IS NOT NULL AND (NEW.status, NEW.result, NEW.error, NEW.recorded_at,
                                            NEW.completion, NEW.batch_result, NEW.outcome_issue,
                                            NEW.publishable, NEW.normal_zero_candidates, NEW.verification_issues)
                IS DISTINCT FROM (OLD.status, OLD.result, OLD.error, OLD.recorded_at,
                                  OLD.completion, OLD.batch_result, OLD.outcome_issue,
                                  OLD.publishable, OLD.normal_zero_candidates, OLD.verification_issues));
    ELSIF TG_TABLE_NAME = 'evaluation_selection_entry' THEN
        changed := (NEW.batch_id, NEW.selection_id, NEW.position, NEW.company_id, NEW.evaluation_id, NEW.snapshot_id,
                    NEW.run_status, NEW.review_reason)
                IS DISTINCT FROM (OLD.batch_id, OLD.selection_id, OLD.position, OLD.company_id, OLD.evaluation_id,
                                  OLD.snapshot_id, OLD.run_status, OLD.review_reason)
            OR (OLD.outcome IS NOT NULL AND (NEW.outcome, NEW.outcome_reason)
                IS DISTINCT FROM (OLD.outcome, OLD.outcome_reason));
    ELSE
        changed := true;
    END IF;
    IF changed THEN
        RAISE EXCEPTION 'evaluation record % cannot be rewritten', TG_TABLE_NAME
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END
$$;
