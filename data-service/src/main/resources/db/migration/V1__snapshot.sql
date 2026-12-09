CREATE TABLE snapshot (
    snapshot_id    TEXT PRIMARY KEY,
    company_id     TEXT        NOT NULL,
    as_of          TIMESTAMPTZ NOT NULL,
    schema_version INT         NOT NULL,
    body           JSONB       NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (company_id, as_of)
);
