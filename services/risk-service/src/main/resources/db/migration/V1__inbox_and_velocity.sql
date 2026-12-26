CREATE TABLE inbox_processed_events (
    consumer_name VARCHAR(120) NOT NULL,
    event_id      UUID         NOT NULL,
    processed_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_name, event_id)
);

-- Payments accepted per merchant, currency and minute.
CREATE TABLE merchant_velocity_buckets (
    merchant_id   UUID        NOT NULL,
    bucket_start  TIMESTAMPTZ NOT NULL,
    currency      CHAR(3)     NOT NULL,
    payment_count BIGINT      NOT NULL CHECK (payment_count > 0),
    amount_minor  BIGINT      NOT NULL CHECK (amount_minor > 0),
    PRIMARY KEY (merchant_id, bucket_start, currency)
);
