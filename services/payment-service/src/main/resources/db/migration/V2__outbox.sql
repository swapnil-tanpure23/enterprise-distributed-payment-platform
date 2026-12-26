-- "sequence" gives the publishing order. Within one key it matches commit order, because changes to
-- one payment are serialized by its row lock.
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
