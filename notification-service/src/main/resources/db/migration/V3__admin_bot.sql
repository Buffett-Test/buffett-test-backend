-- Backend #50 (B08): the admin bot's records. First, every Telegram update it has taken, so a command runs at most once. The row is written
-- before the command runs; after a restart Telegram delivers the unacknowledged updates again and the ones found here
-- are skipped, also when the process stopped between writing the row and running the command. The next getUpdates
-- offset is the largest update_id here plus one. Only the outcome is kept, not the message text or who sent it.
--   ACCEPTED: from the admin chat and an allowed user, handed to the command handler
--   IGNORED:  any other chat, user, bot or update kind; no answer
--   STALE:    an allowed command older than the bot's limit (left over while polling was off); not run
CREATE TABLE admin_update (
    update_id bigint PRIMARY KEY CHECK (update_id >= 0),
    received_at timestamptz NOT NULL,
    outcome text NOT NULL CHECK (outcome IN ('ACCEPTED', 'IGNORED', 'STALE'))
);

CREATE FUNCTION admin_update_frozen() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'admin bot updates are never changed or deleted' USING ERRCODE = 'integrity_constraint_violation';
END
$$;

CREATE TRIGGER admin_update_no_update BEFORE UPDATE OR DELETE ON admin_update
    FOR EACH ROW EXECUTE FUNCTION admin_update_frozen();
CREATE TRIGGER admin_update_no_truncate BEFORE TRUNCATE ON admin_update
    FOR EACH STATEMENT EXECUTE FUNCTION admin_update_frozen();

-- The second step of an irreversible admin command (/recover, /resend, /revoke): the bot shows what would happen and
-- keeps the command here under a one-time code. Only /confirm <code> from the same user within five minutes runs it,
-- once: using the code sets used_at, and nothing else ever changes. Expired and used codes stay as a record.
CREATE TABLE admin_confirmation (
    code text PRIMARY KEY CHECK (code ~ '^[A-Z2-9]{6}$'),
    command text NOT NULL CHECK (command IN ('RECOVER', 'RESEND', 'REVOKE')),
    target text NOT NULL CHECK (target <> ''),
    reason text,
    confirmed_not_posted boolean NOT NULL DEFAULT false,
    requested_by bigint NOT NULL,
    requested_at timestamptz NOT NULL,
    expires_at timestamptz NOT NULL,
    used_at timestamptz,
    CHECK (expires_at > requested_at),
    CHECK ((command = 'REVOKE') = (reason IS NOT NULL AND reason <> '')),
    CHECK (confirmed_not_posted = false OR command = 'RESEND'),
    CHECK (used_at IS NULL OR (used_at >= requested_at AND used_at < expires_at))
);

CREATE FUNCTION admin_confirmation_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.used_at IS NOT NULL OR NEW.used_at IS NULL
        OR (NEW.code, NEW.command, NEW.target, NEW.reason, NEW.confirmed_not_posted, NEW.requested_by,
            NEW.requested_at, NEW.expires_at)
           IS DISTINCT FROM (OLD.code, OLD.command, OLD.target, OLD.reason, OLD.confirmed_not_posted,
            OLD.requested_by, OLD.requested_at, OLD.expires_at) THEN
        RAISE EXCEPTION 'admin confirmation % can only be used once', OLD.code
            USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END
$$;

CREATE TRIGGER admin_confirmation_guard BEFORE UPDATE ON admin_confirmation
    FOR EACH ROW EXECUTE FUNCTION admin_confirmation_guard();
CREATE TRIGGER admin_confirmation_no_delete BEFORE DELETE ON admin_confirmation
    FOR EACH ROW EXECUTE FUNCTION admin_update_frozen();
CREATE TRIGGER admin_confirmation_no_truncate BEFORE TRUNCATE ON admin_confirmation
    FOR EACH STATEMENT EXECUTE FUNCTION admin_update_frozen();
