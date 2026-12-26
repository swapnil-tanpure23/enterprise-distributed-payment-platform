CREATE TABLE merchants (
    id                 UUID PRIMARY KEY,
    external_reference VARCHAR(120) NOT NULL,
    legal_name         VARCHAR(200) NOT NULL,
    display_name       VARCHAR(160) NOT NULL,
    status             VARCHAR(30)  NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED')),
    default_currency   CHAR(3)      NOT NULL,
    created_at         TIMESTAMPTZ  NOT NULL,
    updated_at         TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uq_merchants_external_reference UNIQUE (external_reference)
);

-- Limits are in minor units of the merchant's default currency.
CREATE TABLE merchant_limits (
    merchant_id                 UUID PRIMARY KEY REFERENCES merchants (id),
    per_transaction_limit_minor BIGINT      NOT NULL CHECK (per_transaction_limit_minor > 0),
    daily_limit_minor           BIGINT      NOT NULL,
    updated_at                  TIMESTAMPTZ NOT NULL,
    CHECK (daily_limit_minor >= per_transaction_limit_minor)
);

CREATE TABLE merchant_credentials (
    id                UUID PRIMARY KEY,
    merchant_id       UUID         NOT NULL REFERENCES merchants (id),
    credential_prefix VARCHAR(24)  NOT NULL UNIQUE,
    secret_hash       VARCHAR(255) NOT NULL,
    status            VARCHAR(20)  NOT NULL CHECK (status IN ('ACTIVE', 'REVOKED')),
    created_at        TIMESTAMPTZ  NOT NULL,
    expires_at        TIMESTAMPTZ,
    revoked_at        TIMESTAMPTZ,
    CHECK ((status = 'REVOKED') = (revoked_at IS NOT NULL))
);

CREATE INDEX idx_merchant_credentials_merchant ON merchant_credentials (merchant_id, created_at);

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
