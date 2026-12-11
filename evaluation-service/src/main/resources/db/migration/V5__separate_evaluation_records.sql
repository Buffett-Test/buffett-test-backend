-- B03-01: Small evaluations (provisional, per company) and Large selections (final, per batch attempt) are stored
-- apart. Every stored result names the snapshot it was made from, and the record is append-only: a re-evaluation
-- or reselection adds rows and never rewrites earlier ones.

-- Small: each attempt carries its pinned snapshot and the provisional comparability the worker reported.
ALTER TABLE evaluation_batch_small_attempt ADD COLUMN snapshot_id text;
UPDATE evaluation_batch_small_attempt attempt SET snapshot_id = target.snapshot_id
FROM evaluation_batch_target target
WHERE target.batch_id = attempt.batch_id AND target.company_id = attempt.company_id;
ALTER TABLE evaluation_batch_small_attempt
    ALTER COLUMN snapshot_id SET NOT NULL,
    ADD COLUMN comparability_status text,
    ADD COLUMN time_status text,
    ADD CONSTRAINT small_attempt_reference UNIQUE (batch_id, company_id, evaluation_id, snapshot_id),
    ADD CONSTRAINT small_attempt_comparability CHECK (
        (comparability_status IS NULL AND time_status IS NULL) OR status = 'COMPLETED'),
    ADD CONSTRAINT small_attempt_comparability_status CHECK (comparability_status IN
        ('COMPARABLE', 'DATA_INSUFFICIENT', 'JUDGMENT_DEFERRED', 'MINIMUM_CONDITION_FAILED')),
    ADD CONSTRAINT small_attempt_time_status CHECK (time_status IN ('VERIFIED', 'UNVERIFIED', 'CONTAMINATED'));

-- Large: the batch-level outcome the worker reported. A normal zero-candidate result (COMPLETED with
-- NO_CANDIDATES_AMONG_COMPARED) stays distinct from a failed selection (FAILED with its error).
ALTER TABLE evaluation_batch_selection
    ADD COLUMN completion text,
    ADD COLUMN batch_result text,
    ADD COLUMN outcome_issue text,
    ADD CONSTRAINT selection_outcome CHECK (
        (completion IS NULL AND batch_result IS NULL AND outcome_issue IS NULL) OR status = 'COMPLETED'),
    ADD CONSTRAINT selection_completion CHECK (completion IN ('FULL', 'PARTIAL', 'INVALID')),
    ADD CONSTRAINT selection_batch_result CHECK (batch_result IN
        ('SELECTED', 'NO_CANDIDATES_AMONG_COMPARED', 'NO_COMPARABLE', 'INVALID_INPUT'));

-- Large per company: the Small attempt and snapshot each entry was built from, and the final outcome of that
-- company in this selection. Entries are written when the selection begins; the outcome once, with the result.
CREATE TABLE evaluation_selection_entry (
    batch_id text NOT NULL,
    selection_id text NOT NULL,
    position integer NOT NULL,
    company_id text NOT NULL,
    evaluation_id text,
    snapshot_id text,
    run_status text NOT NULL CHECK (run_status IN ('COMPLETED', 'FAILED', 'NOT_EVALUATED')),
    review_reason text,
    outcome text CHECK (outcome IN ('CANDIDATE', 'NOT_APPLICABLE', 'DATA_INSUFFICIENT', 'JUDGMENT_DEFERRED',
                                    'MINIMUM_CONDITION_FAILED', 'FAILED', 'NOT_EVALUATED', 'REVIEW_REQUIRED')),
    outcome_reason text,
    PRIMARY KEY (selection_id, company_id),
    UNIQUE (selection_id, position),
    FOREIGN KEY (batch_id, selection_id) REFERENCES evaluation_batch_selection (batch_id, selection_id),
    FOREIGN KEY (batch_id, company_id, evaluation_id, snapshot_id)
        REFERENCES evaluation_batch_small_attempt (batch_id, company_id, evaluation_id, snapshot_id),
    CHECK ((evaluation_id IS NULL) = (snapshot_id IS NULL)),
    CHECK (run_status = 'NOT_EVALUATED' OR evaluation_id IS NOT NULL),
    CHECK (review_reason IS NULL OR run_status = 'COMPLETED'),
    CHECK (outcome_reason IS NULL OR outcome IS NOT NULL)
);

-- Append-only guards. Rows are never deleted. Identity, inputs and snapshot references never change; a job ID and
-- a terminal result are written once. Only the current-attempt pointers (target evaluation, batch selection) move.
CREATE FUNCTION evaluation_record_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'evaluation record % is append-only (%)', TG_TABLE_NAME, TG_OP
        USING ERRCODE = 'integrity_constraint_violation';
END
$$;

CREATE FUNCTION evaluation_record_guard() RETURNS trigger LANGUAGE plpgsql AS $$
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
                                            NEW.completion, NEW.batch_result, NEW.outcome_issue)
                IS DISTINCT FROM (OLD.status, OLD.result, OLD.error, OLD.recorded_at,
                                  OLD.completion, OLD.batch_result, OLD.outcome_issue));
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

CREATE TRIGGER evaluation_batch_guard BEFORE UPDATE ON evaluation_batch
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_guard();
CREATE TRIGGER evaluation_batch_target_guard BEFORE UPDATE ON evaluation_batch_target
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_guard();
CREATE TRIGGER evaluation_batch_small_attempt_guard BEFORE UPDATE ON evaluation_batch_small_attempt
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_guard();
CREATE TRIGGER evaluation_batch_selection_guard BEFORE UPDATE ON evaluation_batch_selection
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_guard();
CREATE TRIGGER evaluation_selection_entry_guard BEFORE UPDATE ON evaluation_selection_entry
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_guard();

CREATE TRIGGER evaluation_batch_no_delete BEFORE DELETE ON evaluation_batch
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_batch_target_no_delete BEFORE DELETE ON evaluation_batch_target
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_batch_small_attempt_no_delete BEFORE DELETE ON evaluation_batch_small_attempt
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_batch_selection_no_delete BEFORE DELETE ON evaluation_batch_selection
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_selection_entry_no_delete BEFORE DELETE ON evaluation_selection_entry
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_append_only();

CREATE TRIGGER evaluation_batch_no_truncate BEFORE TRUNCATE ON evaluation_batch
    FOR EACH STATEMENT EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_batch_target_no_truncate BEFORE TRUNCATE ON evaluation_batch_target
    FOR EACH STATEMENT EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_batch_small_attempt_no_truncate BEFORE TRUNCATE ON evaluation_batch_small_attempt
    FOR EACH STATEMENT EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_batch_selection_no_truncate BEFORE TRUNCATE ON evaluation_batch_selection
    FOR EACH STATEMENT EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_selection_entry_no_truncate BEFORE TRUNCATE ON evaluation_selection_entry
    FOR EACH STATEMENT EXECUTE FUNCTION evaluation_record_append_only();
