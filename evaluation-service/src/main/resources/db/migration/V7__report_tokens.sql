-- B03-03: private report links. A report freezes the user-facing body of one publishable selection when it is
-- issued; its token never expires and is only revoked. The token itself is not stored, only its SHA-256 hash.
CREATE TABLE evaluation_report (
    report_id text PRIMARY KEY,
    batch_id text NOT NULL,
    selection_id text NOT NULL,
    token_hash bytea NOT NULL UNIQUE CHECK (octet_length(token_hash) = 32),
    report jsonb NOT NULL CHECK (jsonb_typeof(report) = 'object'),
    issued_at timestamptz NOT NULL,
    revoked_at timestamptz,
    revoke_reason text,
    FOREIGN KEY (batch_id, selection_id) REFERENCES evaluation_batch_selection (batch_id, selection_id),
    CHECK ((revoked_at IS NULL) = (revoke_reason IS NULL)),
    CHECK (revoked_at IS NULL OR revoked_at >= issued_at)
);

-- At most one live link per selection: issuing again returns it; a new link needs the old one revoked first.
CREATE UNIQUE INDEX evaluation_report_live ON evaluation_report (selection_id) WHERE revoked_at IS NULL;

-- Only a selection whose result the evaluation service verified as publishable gets a report, and a report is never
-- rewritten: the one change allowed is revoking it, once.
CREATE FUNCTION evaluation_report_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'INSERT' THEN
        IF NOT EXISTS (SELECT 1 FROM evaluation_batch_selection
                       WHERE batch_id = NEW.batch_id AND selection_id = NEW.selection_id AND publishable) THEN
            RAISE EXCEPTION 'a report needs a selection verified as publishable'
                USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        RETURN NEW;
    END IF;
    IF (NEW.report_id, NEW.batch_id, NEW.selection_id, NEW.token_hash, NEW.report, NEW.issued_at)
            IS DISTINCT FROM (OLD.report_id, OLD.batch_id, OLD.selection_id, OLD.token_hash, OLD.report, OLD.issued_at)
        OR (OLD.revoked_at IS NOT NULL AND (NEW.revoked_at, NEW.revoke_reason)
            IS DISTINCT FROM (OLD.revoked_at, OLD.revoke_reason)) THEN
        RAISE EXCEPTION 'evaluation record % cannot be rewritten', TG_TABLE_NAME
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER evaluation_report_guard BEFORE INSERT OR UPDATE ON evaluation_report
    FOR EACH ROW EXECUTE FUNCTION evaluation_report_guard();
CREATE TRIGGER evaluation_report_no_delete BEFORE DELETE ON evaluation_report
    FOR EACH ROW EXECUTE FUNCTION evaluation_record_append_only();
CREATE TRIGGER evaluation_report_no_truncate BEFORE TRUNCATE ON evaluation_report
    FOR EACH STATEMENT EXECUTE FUNCTION evaluation_record_append_only();
