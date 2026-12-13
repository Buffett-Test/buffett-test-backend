-- B04: one channel post per selectionId (decision record §14 "ID 이름", §30). The request and the message built from it
-- are frozen when accepted. send_started_at is written before each Telegram call and cleared only when Telegram
-- certainly did not post (429 or a connection that never opened); a start left behind by a restart means UNKNOWN.
-- Once POSTED, FAILED or UNKNOWN the row never changes, and no row is deleted.
CREATE TABLE publication (
    selection_id text PRIMARY KEY,
    kind text NOT NULL CHECK (kind IN ('CANDIDATES', 'NO_CANDIDATES')),
    request jsonb NOT NULL CHECK (jsonb_typeof(request) = 'object'),
    message text NOT NULL CHECK (char_length(message) BETWEEN 1 AND 4096),
    accepted_at timestamptz NOT NULL,
    status text NOT NULL CHECK (status IN ('ACCEPTED', 'POSTED', 'FAILED', 'UNKNOWN')),
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 4),
    first_attempt_at timestamptz,
    send_started_at timestamptz,
    next_attempt_at timestamptz,
    posted_at timestamptz,
    message_id bigint,
    error_code text,
    finished_at timestamptz,
    CHECK ((attempts = 0) = (first_attempt_at IS NULL)),
    CHECK ((status = 'POSTED') = (posted_at IS NOT NULL AND message_id IS NOT NULL)),
    CHECK ((status = 'ACCEPTED') = (finished_at IS NULL)),
    CHECK (status <> 'ACCEPTED' OR error_code IS NULL),
    CHECK (status <> 'POSTED' OR error_code IS NULL),
    CHECK (status <> 'FAILED' OR error_code IN ('TELEGRAM_REJECTED', 'TELEGRAM_UNAVAILABLE')),
    CHECK (status <> 'UNKNOWN' OR error_code = 'TELEGRAM_RESPONSE_LOST'),
    CHECK (status = 'ACCEPTED' OR attempts >= 1)
);

CREATE INDEX publication_due ON publication (accepted_at, selection_id) WHERE status = 'ACCEPTED';

CREATE FUNCTION publication_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF (NEW.selection_id, NEW.kind, NEW.request, NEW.message, NEW.accepted_at)
            IS DISTINCT FROM (OLD.selection_id, OLD.kind, OLD.request, OLD.message, OLD.accepted_at)
        OR OLD.status <> 'ACCEPTED'
        OR NEW.attempts < OLD.attempts THEN
        RAISE EXCEPTION 'publication % cannot be rewritten', OLD.selection_id
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END
$$;

CREATE FUNCTION publication_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'publication records are never deleted' USING ERRCODE = 'integrity_constraint_violation';
END
$$;

CREATE TRIGGER publication_guard BEFORE UPDATE ON publication
    FOR EACH ROW EXECUTE FUNCTION publication_guard();
CREATE TRIGGER publication_no_delete BEFORE DELETE ON publication
    FOR EACH ROW EXECUTE FUNCTION publication_append_only();
CREATE TRIGGER publication_no_truncate BEFORE TRUNCATE ON publication
    FOR EACH STATEMENT EXECUTE FUNCTION publication_append_only();
