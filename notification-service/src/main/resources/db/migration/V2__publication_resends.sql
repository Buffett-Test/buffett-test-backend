-- Backend #50: an admin resend of a channel post that FAILED, or that was UNKNOWN and the admin confirmed was not
-- posted. The original record stays as it is; each resend is a new row, numbered per selection. A resend is one
-- Telegram call: the row is written (SENDING) before the call and judged once after it, by the same rules as the first
-- post but without automatic retries. A SENDING row left behind by a restart means UNKNOWN. Once judged it never
-- changes, and no row is deleted.
CREATE TABLE publication_resend (
    selection_id text NOT NULL REFERENCES publication (selection_id),
    resend_no integer NOT NULL CHECK (resend_no >= 1),
    confirmed_not_posted boolean NOT NULL,
    requested_at timestamptz NOT NULL,
    status text NOT NULL CHECK (status IN ('SENDING', 'POSTED', 'FAILED', 'UNKNOWN')),
    posted_at timestamptz,
    message_id bigint,
    error_code text,
    finished_at timestamptz,
    PRIMARY KEY (selection_id, resend_no),
    CHECK ((status = 'POSTED') = (posted_at IS NOT NULL AND message_id IS NOT NULL)),
    CHECK ((status = 'SENDING') = (finished_at IS NULL)),
    CHECK (status IN ('FAILED', 'UNKNOWN') = (error_code IS NOT NULL)),
    CHECK (status <> 'FAILED' OR error_code IN ('TELEGRAM_REJECTED', 'TELEGRAM_UNAVAILABLE')),
    CHECK (status <> 'UNKNOWN' OR error_code = 'TELEGRAM_RESPONSE_LOST')
);

-- One resend in flight and at most one post per selection.
CREATE UNIQUE INDEX publication_resend_one_sending ON publication_resend (selection_id) WHERE status = 'SENDING';
CREATE UNIQUE INDEX publication_resend_one_posted ON publication_resend (selection_id) WHERE status = 'POSTED';

CREATE FUNCTION publication_resend_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.selection_id, NEW.resend_no, NEW.confirmed_not_posted, NEW.requested_at)
            IS DISTINCT FROM (OLD.selection_id, OLD.resend_no, OLD.confirmed_not_posted, OLD.requested_at)
        OR OLD.status <> 'SENDING' THEN
        RAISE EXCEPTION 'publication resend %/% cannot be rewritten', OLD.selection_id, OLD.resend_no
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER publication_resend_guard BEFORE UPDATE ON publication_resend
    FOR EACH ROW EXECUTE FUNCTION publication_resend_guard();
CREATE TRIGGER publication_resend_no_delete BEFORE DELETE ON publication_resend
    FOR EACH ROW EXECUTE FUNCTION publication_append_only();
CREATE TRIGGER publication_resend_no_truncate BEFORE TRUNCATE ON publication_resend
    FOR EACH STATEMENT EXECUTE FUNCTION publication_append_only();
