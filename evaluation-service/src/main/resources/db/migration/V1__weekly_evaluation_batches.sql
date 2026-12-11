CREATE TABLE evaluation_batch (
    batch_id text PRIMARY KEY,
    as_of timestamptz NOT NULL,
    price_date date NOT NULL,
    conditions jsonb NOT NULL,
    current_selection_id text
);

CREATE TABLE evaluation_batch_target (
    batch_id text NOT NULL REFERENCES evaluation_batch (batch_id),
    company_id text NOT NULL,
    snapshot_id text NOT NULL,
    evaluation_id text NOT NULL,
    PRIMARY KEY (batch_id, company_id)
);

CREATE TABLE evaluation_batch_small_attempt (
    evaluation_id text PRIMARY KEY,
    batch_id text NOT NULL,
    company_id text NOT NULL,
    job_id text,
    FOREIGN KEY (batch_id, company_id) REFERENCES evaluation_batch_target (batch_id, company_id)
);

CREATE TABLE evaluation_batch_selection (
    batch_id text NOT NULL REFERENCES evaluation_batch (batch_id),
    selection_id text NOT NULL UNIQUE,
    request_hash bytea NOT NULL,
    job_id text,
    PRIMARY KEY (batch_id, selection_id)
);

ALTER TABLE evaluation_batch
    ADD CONSTRAINT evaluation_batch_current_selection_fk
    FOREIGN KEY (batch_id, current_selection_id)
    REFERENCES evaluation_batch_selection (batch_id, selection_id);
