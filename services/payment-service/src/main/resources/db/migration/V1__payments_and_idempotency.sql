CREATE TABLE payments (
    id                       UUID PRIMARY KEY,
    merchant_id              UUID         NOT NULL,
    merchant_reference       VARCHAR(120) NOT NULL,
    amount_minor             BIGINT       NOT NULL CHECK (amount_minor > 0),
    currency                 CHAR(3)      NOT NULL,
    payment_method_token_ref VARCHAR(160) NOT NULL,
    capture_mode             VARCHAR(20)  NOT NULL,
    description              VARCHAR(240),
    status                   VARCHAR(40)  NOT NULL,
    provider_reference       VARCHAR(160),
    failure_code             VARCHAR(80),
    version                  BIGINT       NOT NULL DEFAULT 0,
    created_at               TIMESTAMPTZ  NOT NULL,
    updated_at               TIMESTAMPTZ  NOT NULL,
    -- One payment per merchant order reference; see ADR 0015.
    CONSTRAINT uq_payments_merchant_reference UNIQUE (merchant_id, merchant_reference)
);

CREATE INDEX idx_payments_merchant_created ON payments (merchant_id, created_at DESC, id DESC);
CREATE INDEX idx_payments_status_created ON payments (status, created_at);

-- "sequence" orders transitions recorded in the same instant.
CREATE TABLE payment_state_transitions (
    id             UUID PRIMARY KEY,
    payment_id     UUID        NOT NULL REFERENCES payments (id),
    sequence       INT         NOT NULL,
    from_status    VARCHAR(40),
    to_status      VARCHAR(40) NOT NULL,
    reason_code    VARCHAR(80),
    correlation_id VARCHAR(100),
    occurred_at    TIMESTAMPTZ NOT NULL,
    UNIQUE (payment_id, sequence)
);

CREATE TABLE idempotency_records (
    merchant_id         UUID         NOT NULL,
    idempotency_key     VARCHAR(160) NOT NULL,
    request_fingerprint CHAR(64)     NOT NULL,
    resource_id         UUID         NOT NULL,
    response_status     INT          NOT NULL,
    response_body       JSONB        NOT NULL,
    created_at          TIMESTAMPTZ  NOT NULL,
    expires_at          TIMESTAMPTZ,
    PRIMARY KEY (merchant_id, idempotency_key)
);

-- Accepted volume per merchant and UTC day. Updating this row serializes concurrent requests
-- against the daily limit.
CREATE TABLE merchant_daily_usage (
    merchant_id  UUID    NOT NULL,
    usage_date   DATE    NOT NULL,
    currency     CHAR(3) NOT NULL,
    amount_minor BIGINT  NOT NULL CHECK (amount_minor >= 0),
    PRIMARY KEY (merchant_id, usage_date, currency)
);
