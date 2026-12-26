-- A rule set never changes once it is published. To change a rule, a migration adds a new set and
-- makes that one active, so every decision can be traced to the exact rules behind it.
CREATE TABLE risk_rule_sets (
    version    VARCHAR(80) PRIMARY KEY,
    active     BOOLEAN     NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX uq_risk_rule_sets_active ON risk_rule_sets (active) WHERE active;

CREATE TABLE risk_rules (
    rule_set_version VARCHAR(80)  NOT NULL REFERENCES risk_rule_sets (version),
    rule_key         VARCHAR(100) NOT NULL,
    enabled          BOOLEAN      NOT NULL,
    rule_config      JSONB        NOT NULL,
    PRIMARY KEY (rule_set_version, rule_key)
);

-- The inputs are kept too, so that a decision can be explained and repeated.
CREATE TABLE risk_decisions (
    payment_id               UUID PRIMARY KEY,
    merchant_id              UUID         NOT NULL,
    amount_minor             BIGINT       NOT NULL CHECK (amount_minor > 0),
    currency                 CHAR(3)      NOT NULL,
    payment_method_token_ref VARCHAR(160) NOT NULL,
    requested_at             TIMESTAMPTZ  NOT NULL,
    decision                 VARCHAR(20)  NOT NULL,
    reason_codes             JSONB        NOT NULL,
    rule_set_version         VARCHAR(80)  NOT NULL REFERENCES risk_rule_sets (version),
    decided_at               TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_risk_decisions_merchant ON risk_decisions (merchant_id, requested_at);
CREATE INDEX idx_risk_decisions_review ON risk_decisions (decided_at) WHERE decision = 'REVIEW';

-- What analysts decided. One review per payment, and never changed.
CREATE TABLE risk_reviews (
    payment_id  UUID PRIMARY KEY REFERENCES risk_decisions (payment_id),
    decision    VARCHAR(20)  NOT NULL CHECK (decision IN ('APPROVE', 'DECLINE')),
    note        VARCHAR(500) NOT NULL,
    reviewed_by VARCHAR(120) NOT NULL,
    reviewed_at TIMESTAMPTZ  NOT NULL
);

-- Every change of a merchant's risk level. The latest row is the current one.
CREATE TABLE merchant_risk_levels (
    sequence    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    merchant_id UUID         NOT NULL,
    level       VARCHAR(20)  NOT NULL CHECK (level IN ('NORMAL', 'HIGH', 'BLOCKED')),
    note        VARCHAR(500) NOT NULL,
    set_by      VARCHAR(120) NOT NULL,
    set_at      TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_merchant_risk_levels_current ON merchant_risk_levels (merchant_id, sequence DESC);

CREATE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

CREATE TRIGGER risk_rules_immutable BEFORE UPDATE OR DELETE ON risk_rules
    FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TRIGGER risk_decisions_immutable BEFORE UPDATE OR DELETE ON risk_decisions
    FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TRIGGER risk_reviews_immutable BEFORE UPDATE OR DELETE ON risk_reviews
    FOR EACH ROW EXECUTE FUNCTION reject_change();
CREATE TRIGGER merchant_risk_levels_immutable BEFORE UPDATE OR DELETE ON merchant_risk_levels
    FOR EACH ROW EXECUTE FUNCTION reject_change();

-- Sample thresholds, in minor units. A currency without thresholds always goes to review.
INSERT INTO risk_rule_sets (version, active) VALUES ('2026-12', TRUE);
INSERT INTO risk_rules (rule_set_version, rule_key, enabled, rule_config) VALUES
    ('2026-12', 'amount', TRUE,
     '{"INR": {"reviewFrom": 5000000, "declineFrom": 50000000},
       "USD": {"reviewFrom": 100000, "declineFrom": 1000000},
       "EUR": {"reviewFrom": 100000, "declineFrom": 1000000},
       "GBP": {"reviewFrom": 100000, "declineFrom": 1000000},
       "JPY": {"reviewFrom": 100000, "declineFrom": 1000000}}'),
    ('2026-12', 'blocked_instrument', TRUE, '{"tokens": ["tok_test_blocked"]}'),
    ('2026-12', 'merchant_level', TRUE, '{}'),
    ('2026-12', 'velocity', TRUE, '{"windowMinutes": 5, "reviewFrom": 100, "declineFrom": 500}'),
    ('2026-12', 'repeated_attempts', TRUE, '{"windowMinutes": 10, "reviewFrom": 5}');

-- "sequence" gives the publishing order. Within one key it matches commit order, because one payment
-- is decided and reviewed one step at a time.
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
