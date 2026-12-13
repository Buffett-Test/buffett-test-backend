-- B04: the Monday 09:00 publication decision, exactly one per batch and never rewritten (decision record §15, §30).
-- CANDIDATES and NO_CANDIDATES keep the request handed to the notification service; HELD keeps its reason and, for
-- NOT_PUBLISHABLE, the issues behind it. Only the hand-over result is added later, once: delivered (the notification
-- service took it) or delivery failed (not taken by Monday 10:00). The Telegram result lives in the notification service.
CREATE TABLE evaluation_publication (
    batch_id text PRIMARY KEY REFERENCES evaluation_batch (batch_id),
    decision text NOT NULL CHECK (decision IN ('CANDIDATES', 'NO_CANDIDATES', 'HELD')),
    selection_id text,
    hold_reason text CHECK (hold_reason IN ('NO_RESULT_BY_CUTOFF', 'NOT_PUBLISHABLE', 'NOT_VERIFIED')),
    hold_issues jsonb CHECK (hold_issues IS NULL OR jsonb_typeof(hold_issues) = 'array'),
    request jsonb CHECK (request IS NULL OR jsonb_typeof(request) = 'object'),
    decided_at timestamptz NOT NULL,
    delivered_at timestamptz,
    delivery_failed_at timestamptz,
    FOREIGN KEY (batch_id, selection_id) REFERENCES evaluation_batch_selection (batch_id, selection_id),
    CHECK ((decision = 'HELD') = (hold_reason IS NOT NULL)),
    CHECK ((decision = 'HELD') = (request IS NULL)),
    CHECK (decision = 'HELD' OR (selection_id IS NOT NULL AND hold_issues IS NULL
                                 AND request ->> 'selectionId' = selection_id AND request ->> 'kind' = decision)),
    CHECK (decision <> 'HELD' OR (delivered_at IS NULL AND delivery_failed_at IS NULL)),
    CHECK (delivered_at IS NULL OR delivery_failed_at IS NULL)
);

CREATE FUNCTION evaluation_publication_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NEW.decision = 'CANDIDATES' AND NOT EXISTS (
                SELECT 1 FROM evaluation_batch_selection
                WHERE batch_id = NEW.batch_id AND selection_id = NEW.selection_id AND publishable) THEN
            RAISE EXCEPTION 'candidates need a selection verified as publishable'
                USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        IF NEW.decision = 'NO_CANDIDATES' AND NOT EXISTS (
                SELECT 1 FROM evaluation_batch_selection
                WHERE batch_id = NEW.batch_id AND selection_id = NEW.selection_id AND normal_zero_candidates) THEN
            RAISE EXCEPTION 'a no-candidate notice needs a selection verified as a normal zero'
                USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        RETURN NEW;
    END IF;
    IF (NEW.batch_id, NEW.decision, NEW.selection_id, NEW.hold_reason, NEW.hold_issues, NEW.request, NEW.decided_at)
            IS DISTINCT FROM (OLD.batch_id, OLD.decision, OLD.selection_id, OLD.hold_reason, OLD.hold_issues,
                              OLD.request, OLD.decided_at)
        OR (OLD.delivered_at IS NOT NULL OR OLD.delivery_failed_at IS NOT NULL) THEN
        RAISE EXCEPTION 'evaluation record % cannot be rewritten', TG_TABLE_NAME
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER evaluation_publication_guard BEFORE INSERT OR UPDATE ON evaluation_publication
    FOR EACH ROW EXECUTE FUNCTION evaluation_publication_guard();
CREATE TRIGGER evaluation_publication_no_delete BEFORE DELETE ON evaluation_publication
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_publication_no_truncate BEFORE TRUNCATE ON evaluation_publication
    FOR EACH STATEMENT EXECUTE FUNCTION evaluation_record_append_only();
