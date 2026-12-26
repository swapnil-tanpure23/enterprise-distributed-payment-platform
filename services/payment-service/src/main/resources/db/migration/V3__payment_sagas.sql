CREATE TABLE inbox_processed_events (
    consumer_name VARCHAR(120) NOT NULL,
    event_id      UUID         NOT NULL,
    processed_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_name, event_id)
);

-- Where each payment stands with the other services. Always changed under the payment's row lock.
CREATE TABLE payment_sagas (
    payment_id      UUID PRIMARY KEY REFERENCES payments (id),
    current_step    VARCHAR(60) NOT NULL,
    -- The provider operation. Set once, so that every repeat asks for the same charge.
    operation_id    UUID UNIQUE,
    requests_sent   INT         NOT NULL,
    -- When to ask again if no answer arrives. Null while nothing is expected.
    next_request_at TIMESTAMPTZ,
    started_at      TIMESTAMPTZ NOT NULL,
    updated_at      TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_payment_sagas_due ON payment_sagas (next_request_at)
    WHERE next_request_at IS NOT NULL;

CREATE INDEX idx_payment_sagas_waiting_for_people ON payment_sagas (current_step)
    WHERE current_step IN ('RISK_REVIEW', 'MANUAL_RESOLUTION');

-- Payments accepted before risk evaluation existed have been waiting for it.
INSERT INTO payment_sagas (payment_id, current_step, requests_sent, next_request_at, started_at,
                           updated_at)
SELECT id, 'RISK_EVALUATION', 0, now(), now(), now() FROM payments WHERE status = 'PENDING_RISK';
