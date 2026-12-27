CREATE TABLE settlement_files (
    id          UUID PRIMARY KEY,
    object_name VARCHAR(255) NOT NULL,
    -- SHA-256 of the content. Missing if the file was too large to read.
    checksum    CHAR(64),
    status      VARCHAR(20)  NOT NULL CHECK (status IN ('IMPORTED', 'REJECTED')),
    rejection   VARCHAR(240),
    period_from TIMESTAMPTZ,
    period_to   TIMESTAMPTZ,
    row_count   INT          NOT NULL DEFAULT 0,
    received_at TIMESTAMPTZ  NOT NULL,
    CHECK ((status = 'REJECTED') = (rejection IS NOT NULL)),
    CHECK (status = 'REJECTED' OR (checksum IS NOT NULL AND period_from < period_to))
);

-- The same content is imported once, whatever the file is called.
CREATE UNIQUE INDEX uq_settlement_files_checksum ON settlement_files (checksum)
    WHERE status = 'IMPORTED';

-- Our side: every provider operation that ended, as the Processor Adapter reported it.
CREATE TABLE operations (
    id                 UUID PRIMARY KEY,
    payment_id         UUID        NOT NULL,
    type               VARCHAR(20) NOT NULL CHECK (type IN ('CHARGE', 'REFUND')),
    outcome            VARCHAR(20) NOT NULL
        CHECK (outcome IN ('CAPTURED', 'REFUNDED', 'DECLINED', 'FAILED', 'UNRESOLVED')),
    provider_reference VARCHAR(160),
    amount_minor       BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency           CHAR(3)     NOT NULL,
    -- The provider can only have executed it between these times.
    requested_at       TIMESTAMPTZ NOT NULL,
    completed_at       TIMESTAMPTZ NOT NULL,
    state              VARCHAR(20) NOT NULL DEFAULT 'AWAITING_FILE'
        CHECK (state IN ('AWAITING_FILE', 'MATCHED', 'MISMATCHED', 'MISSING', 'NOT_EXPECTED')),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_operations_provider_reference ON operations (provider_reference);
CREATE INDEX idx_operations_awaiting_file ON operations (completed_at)
    WHERE state = 'AWAITING_FILE';

-- The provider's side. The numbers of "id" follow the order of import.
CREATE TABLE settlement_rows (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    file_id            UUID        NOT NULL REFERENCES settlement_files (id),
    line_number        INT         NOT NULL,
    -- All missing if the row is invalid. Its content stays in the file.
    row_reference      VARCHAR(160),
    provider_reference VARCHAR(160),
    our_reference      VARCHAR(160),
    status             VARCHAR(20) CHECK (status IN ('CAPTURED', 'REFUNDED')),
    amount_minor       BIGINT CHECK (amount_minor > 0),
    currency           CHAR(3),
    occurred_at        TIMESTAMPTZ,
    match_status       VARCHAR(40) NOT NULL CHECK (match_status IN (
        'NEW', 'MATCHED', 'REPEATED', 'MISSING_INTERNAL', 'AMOUNT_MISMATCH', 'STATUS_MISMATCH',
        'REFERENCE_MISMATCH', 'DATE_MISMATCH', 'UNRESOLVED', 'DUPLICATE_PROVIDER_ROW',
        'INVALID_ROW')),
    reason             VARCHAR(120),
    operation_id       UUID REFERENCES operations (id),
    UNIQUE (file_id, line_number),
    CHECK ((match_status = 'INVALID_ROW') = (row_reference IS NULL))
);

CREATE INDEX idx_settlement_rows_row_reference ON settlement_rows (row_reference);
CREATE INDEX idx_settlement_rows_provider_reference ON settlement_rows (provider_reference);
CREATE INDEX idx_settlement_rows_our_reference ON settlement_rows (our_reference);
CREATE INDEX idx_settlement_rows_operation ON settlement_rows (operation_id);

-- What a person has to look at: a row, or an operation of ours that no row mentions.
CREATE TABLE reconciliation_exceptions (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    row_id       BIGINT UNIQUE REFERENCES settlement_rows (id),
    operation_id UUID REFERENCES operations (id),
    category     VARCHAR(40) NOT NULL,
    status       VARCHAR(20) NOT NULL DEFAULT 'OPEN'
        CHECK (status IN ('OPEN', 'RESOLVING', 'CLOSED')),
    -- The analyst, or "system" if the reason disappeared without one.
    decided_by   VARCHAR(120),
    note         VARCHAR(500),
    opened_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    closed_at    TIMESTAMPTZ,
    CHECK ((row_id IS NULL) <> (operation_id IS NULL)),
    CHECK ((status = 'CLOSED') = (closed_at IS NOT NULL)),
    CHECK (status = 'OPEN' OR decided_by IS NOT NULL)
);

CREATE UNIQUE INDEX uq_reconciliation_exceptions_operation
    ON reconciliation_exceptions (operation_id) WHERE row_id IS NULL;
CREATE INDEX idx_reconciliation_exceptions_open ON reconciliation_exceptions (id)
    WHERE status <> 'CLOSED';

-- Every decision of a person, also when the exception is opened again later.
CREATE TABLE exception_decisions (
    id           BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    exception_id BIGINT       NOT NULL REFERENCES reconciliation_exceptions (id),
    decision     VARCHAR(20)  NOT NULL CHECK (decision IN ('RESOLVE', 'CLOSE')),
    category     VARCHAR(40)  NOT NULL,
    decided_by   VARCHAR(120) NOT NULL,
    note         VARCHAR(500) NOT NULL,
    decided_at   TIMESTAMPTZ  NOT NULL
);

CREATE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

CREATE TRIGGER exception_decisions_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON exception_decisions
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();

CREATE TABLE inbox_processed_events (
    consumer_name VARCHAR(120) NOT NULL,
    event_id      UUID         NOT NULL,
    processed_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_name, event_id)
);

-- "sequence" gives the publishing order.
CREATE TABLE outbox_events (
    id               UUID PRIMARY KEY,
    sequence         BIGINT GENERATED ALWAYS AS IDENTITY,
    topic            VARCHAR(200) NOT NULL,
    partition_key    VARCHAR(160) NOT NULL,
    aggregate_type   VARCHAR(80)  NOT NULL,
    aggregate_id     UUID         NOT NULL,
    event_type       VARCHAR(120) NOT NULL,
    schema_version   INT          NOT NULL,
    payload          JSONB        NOT NULL,
    occurred_at      TIMESTAMPTZ  NOT NULL,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT now(),
    published_at     TIMESTAMPTZ,
    publish_attempts INT          NOT NULL DEFAULT 0,
    last_error       TEXT,
    -- While in the future, one relay holds the event or it is waiting to be retried.
    claimed_until    TIMESTAMPTZ
);

CREATE INDEX idx_outbox_unpublished ON outbox_events (sequence) WHERE published_at IS NULL;
CREATE INDEX idx_outbox_unpublished_key ON outbox_events (topic, partition_key, sequence)
    WHERE published_at IS NULL;
CREATE INDEX idx_outbox_aggregate ON outbox_events (aggregate_id, sequence);
