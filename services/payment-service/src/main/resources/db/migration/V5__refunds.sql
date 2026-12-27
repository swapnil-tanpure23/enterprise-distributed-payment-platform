-- Totals over the refunds of a payment. The last check is the final guard against refunding more than
-- was captured: no code path can get past it.
ALTER TABLE payments
    ADD COLUMN refunded_minor       BIGINT NOT NULL DEFAULT 0 CHECK (refunded_minor >= 0),
    ADD COLUMN refund_pending_minor BIGINT NOT NULL DEFAULT 0 CHECK (refund_pending_minor >= 0),
    ADD CONSTRAINT refunds_stay_within_the_payment
        CHECK (refunded_minor + refund_pending_minor <= amount_minor);

-- Always changed under the payment's row lock. The ID also names the provider operation and the
-- journal, so that repeating either request cannot refund or post twice.
CREATE TABLE refunds (
    id                 UUID PRIMARY KEY,
    payment_id         UUID         NOT NULL REFERENCES payments (id),
    merchant_id        UUID         NOT NULL,
    amount_minor       BIGINT       NOT NULL CHECK (amount_minor > 0),
    currency           CHAR(3)      NOT NULL,
    reason             VARCHAR(40)  NOT NULL,
    requested_by       VARCHAR(40)  NOT NULL,
    status             VARCHAR(40)  NOT NULL,
    provider_reference VARCHAR(160),
    failure_code       VARCHAR(80),
    version            BIGINT       NOT NULL DEFAULT 0,
    requests_sent      INT          NOT NULL,
    -- When to ask the provider or the ledger again. Null while neither owes an answer.
    next_request_at    TIMESTAMPTZ,
    created_at         TIMESTAMPTZ  NOT NULL,
    updated_at         TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_refunds_payment ON refunds (payment_id, id);
CREATE INDEX idx_refunds_due ON refunds (next_request_at) WHERE next_request_at IS NOT NULL;
CREATE INDEX idx_refunds_waiting_for_people ON refunds (id)
    WHERE status = 'FAILED_REQUIRES_REVIEW';

CREATE TABLE refund_state_transitions (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    refund_id      UUID        NOT NULL REFERENCES refunds (id),
    from_status    VARCHAR(40),
    to_status      VARCHAR(40) NOT NULL,
    correlation_id VARCHAR(100),
    occurred_at    TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_refund_transitions ON refund_state_transitions (refund_id, id);
