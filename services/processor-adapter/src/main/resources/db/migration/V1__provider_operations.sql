CREATE TABLE provider_operations (
    id                       UUID PRIMARY KEY,
    internal_operation_id    UUID         NOT NULL UNIQUE,
    payment_id               UUID         NOT NULL,
    operation_type           VARCHAR(30)  NOT NULL,
    amount_minor             BIGINT       NOT NULL CHECK (amount_minor > 0),
    currency                 CHAR(3)      NOT NULL,
    payment_method_token_ref VARCHAR(160) NOT NULL,
    provider_name            VARCHAR(60)  NOT NULL,
    provider_idempotency_key VARCHAR(160) NOT NULL,
    provider_reference       VARCHAR(160),
    -- REQUESTED and UNKNOWN wait for a worker. IN_FLIGHT is saved before the provider is called, so
    -- finding it after a crash means the charge may have happened.
    status                   VARCHAR(30)  NOT NULL,
    response_code            VARCHAR(80),
    -- Tries in the current state.
    attempts                 INT          NOT NULL DEFAULT 0,
    -- When a worker may take the operation. While one has it, when others may take over.
    next_attempt_at          TIMESTAMPTZ,
    -- Grows with every claim, so that a worker that lost its claim cannot record a result.
    version                  BIGINT       NOT NULL DEFAULT 0,
    unknown_reported         BOOLEAN      NOT NULL DEFAULT FALSE,
    correlation_id           VARCHAR(100) NOT NULL,
    traceparent              VARCHAR(60),
    requested_by_event       UUID         NOT NULL,
    created_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at               TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (provider_name, provider_idempotency_key),
    CHECK ((next_attempt_at IS NULL) = (status IN ('CAPTURED', 'DECLINED', 'FAILED', 'UNRESOLVED')))
);

CREATE INDEX idx_provider_operations_due ON provider_operations (next_attempt_at)
    WHERE next_attempt_at IS NOT NULL;
CREATE INDEX idx_provider_operations_payment ON provider_operations (payment_id);

CREATE TABLE inbox_processed_events (
    consumer_name VARCHAR(120) NOT NULL,
    event_id      UUID         NOT NULL,
    processed_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_name, event_id)
);

-- "sequence" gives the publishing order. Within one key it matches commit order, because changes to
-- one operation are serialized by its row lock.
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
