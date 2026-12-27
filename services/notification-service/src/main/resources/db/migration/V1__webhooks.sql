CREATE TABLE webhook_endpoints (
    id                         UUID PRIMARY KEY,
    merchant_id                UUID          NOT NULL,
    url                        VARCHAR(2000) NOT NULL,
    status                     VARCHAR(30)   NOT NULL
        CHECK (status IN ('PENDING_VERIFICATION', 'ACTIVE', 'DELETED')),
    -- Encrypted with a key that is not in the database. Erased when the endpoint is deleted.
    secret                     BYTEA,
    previous_secret            BYTEA,
    previous_secret_expires_at TIMESTAMPTZ,
    last_verification_at       TIMESTAMPTZ,
    created_at                 TIMESTAMPTZ   NOT NULL,
    updated_at                 TIMESTAMPTZ   NOT NULL,
    CHECK ((secret IS NULL) = (status = 'DELETED')),
    CHECK ((previous_secret IS NULL) = (previous_secret_expires_at IS NULL))
);

CREATE UNIQUE INDEX uq_webhook_endpoints_url ON webhook_endpoints (merchant_id, url)
    WHERE status <> 'DELETED';

-- One row per event and endpoint: the queue and, afterwards, the record of what happened.
CREATE TABLE webhook_deliveries (
    id                UUID PRIMARY KEY,
    endpoint_id       UUID         NOT NULL REFERENCES webhook_endpoints (id),
    merchant_id       UUID         NOT NULL,
    event_id          UUID         NOT NULL,
    event_type        VARCHAR(120) NOT NULL,
    -- The exact text that is signed and sent. JSONB would reorder it.
    payload           TEXT         NOT NULL,
    status            VARCHAR(20)  NOT NULL
        CHECK (status IN ('PENDING', 'DELIVERED', 'FAILED', 'CANCELLED')),
    attempt_count     INT          NOT NULL DEFAULT 0,
    -- Attempts since the delivery was created or last replayed. Limited; attempt_count is not.
    round_attempts    INT          NOT NULL DEFAULT 0,
    -- When a worker may take the delivery. While one has it, when others may take over.
    next_attempt_at   TIMESTAMPTZ,
    in_flight         BOOLEAN      NOT NULL DEFAULT FALSE,
    -- Grows with every claim, so that a worker that lost its claim cannot record a result.
    version           BIGINT       NOT NULL DEFAULT 0,
    last_http_status  INT,
    last_error_code   VARCHAR(80),
    correlation_id    VARCHAR(100) NOT NULL,
    traceparent       VARCHAR(60),
    created_at        TIMESTAMPTZ  NOT NULL,
    updated_at        TIMESTAMPTZ  NOT NULL,
    delivered_at      TIMESTAMPTZ,
    UNIQUE (endpoint_id, event_id),
    CHECK ((next_attempt_at IS NULL) = (status <> 'PENDING')),
    CHECK (status = 'PENDING' OR NOT in_flight)
);

CREATE INDEX idx_webhook_deliveries_due ON webhook_deliveries (endpoint_id, next_attempt_at)
    WHERE next_attempt_at IS NOT NULL;
CREATE INDEX idx_webhook_deliveries_merchant ON webhook_deliveries (merchant_id, id);
CREATE INDEX idx_webhook_deliveries_failed ON webhook_deliveries (id) WHERE status = 'FAILED';

-- A missing number means that the service died during that attempt.
CREATE TABLE webhook_attempts (
    delivery_id  UUID        NOT NULL REFERENCES webhook_deliveries (id),
    number       INT         NOT NULL,
    attempted_at TIMESTAMPTZ NOT NULL,
    duration_ms  INT         NOT NULL,
    http_status  INT,
    error_code   VARCHAR(80),
    PRIMARY KEY (delivery_id, number)
);

CREATE TABLE audit_log (
    id             UUID PRIMARY KEY,
    actor          VARCHAR(120) NOT NULL,
    action         VARCHAR(80)  NOT NULL,
    target_type    VARCHAR(60)  NOT NULL,
    target_id      UUID         NOT NULL,
    detail         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    correlation_id VARCHAR(100),
    occurred_at    TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_audit_log_target ON audit_log (target_type, target_id, occurred_at);

CREATE FUNCTION reject_audit_log_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'audit_log is append-only';
END;
$$;

CREATE TRIGGER audit_log_append_only
    BEFORE UPDATE OR DELETE OR TRUNCATE ON audit_log
    FOR EACH STATEMENT EXECUTE FUNCTION reject_audit_log_change();

CREATE TABLE inbox_processed_events (
    consumer_name VARCHAR(120) NOT NULL,
    event_id      UUID         NOT NULL,
    processed_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_name, event_id)
);
