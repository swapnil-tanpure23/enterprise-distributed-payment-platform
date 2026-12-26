-- What an account is never changes. A mistake in the chart gets a new account.
CREATE TABLE ledger_accounts (
    id              UUID PRIMARY KEY,
    account_code    VARCHAR(80)  NOT NULL UNIQUE,
    account_name    VARCHAR(160) NOT NULL,
    account_type    VARCHAR(30)  NOT NULL CHECK (account_type IN ('ASSET', 'LIABILITY')),
    -- The merchant, for accounts that belong to one.
    owner_reference UUID,
    currency        CHAR(3)      NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (id, currency)
);

CREATE INDEX idx_ledger_accounts_owner ON ledger_accounts (owner_reference);

-- A row here is a posted journal. There are no drafts, so there is no status.
CREATE TABLE journal_transactions (
    id                  UUID PRIMARY KEY,
    source_operation_id UUID         NOT NULL UNIQUE,
    transaction_type    VARCHAR(60)  NOT NULL,
    payment_id          UUID,
    description         VARCHAR(240) NOT NULL,
    -- Fixed with the journal, so that no line can be added later.
    line_count          INT          NOT NULL CHECK (line_count >= 2),
    posted_by           VARCHAR(120) NOT NULL,
    correlation_id      VARCHAR(100) NOT NULL,
    posted_at           TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_journal_transactions_payment ON journal_transactions (payment_id);

CREATE TABLE journal_lines (
    journal_transaction_id UUID    NOT NULL REFERENCES journal_transactions (id),
    line_number            INT     NOT NULL,
    account_id             UUID    NOT NULL,
    currency               CHAR(3) NOT NULL,
    debit_minor            BIGINT  NOT NULL CHECK (debit_minor >= 0),
    credit_minor           BIGINT  NOT NULL CHECK (credit_minor >= 0),
    PRIMARY KEY (journal_transaction_id, line_number),
    -- A line is in its account's currency.
    FOREIGN KEY (account_id, currency) REFERENCES ledger_accounts (id, currency),
    CHECK ((debit_minor > 0) <> (credit_minor > 0))
);

CREATE INDEX idx_journal_lines_account ON journal_lines (account_id);

-- Derived from journal_lines and updated with them. It can be thrown away and rebuilt.
CREATE TABLE account_balance_projection (
    account_id    UUID PRIMARY KEY REFERENCES ledger_accounts (id),
    -- Debits minus credits, whatever the account type, so all balances of a currency add up to 0.
    balance_minor BIGINT      NOT NULL,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE FUNCTION reject_change() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION '% is append-only', TG_TABLE_NAME;
END $$;

CREATE TRIGGER ledger_accounts_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON ledger_accounts
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
CREATE TRIGGER journal_transactions_immutable
    BEFORE UPDATE OR DELETE OR TRUNCATE ON journal_transactions
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();
CREATE TRIGGER journal_lines_immutable BEFORE UPDATE OR DELETE OR TRUNCATE ON journal_lines
    FOR EACH STATEMENT EXECUTE FUNCTION reject_change();

-- The application checks this first. The database checks again when the transaction commits, so
-- that no bug and no manual statement can leave an unbalanced or incomplete journal.
CREATE FUNCTION check_journal() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    journal UUID;
BEGIN
    IF TG_TABLE_NAME = 'journal_lines' THEN
        journal := NEW.journal_transaction_id;
    ELSE
        journal := NEW.id;
    END IF;
    IF (SELECT line_count FROM journal_transactions WHERE id = journal)
        <> (SELECT count(*) FROM journal_lines WHERE journal_transaction_id = journal) THEN
        RAISE EXCEPTION 'Journal % does not have its stated number of lines', journal
            USING ERRCODE = 'check_violation';
    END IF;
    IF EXISTS (SELECT 1 FROM journal_lines WHERE journal_transaction_id = journal
               GROUP BY currency HAVING sum(debit_minor) <> sum(credit_minor)) THEN
        RAISE EXCEPTION 'Journal % is not balanced', journal USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END $$;

CREATE CONSTRAINT TRIGGER journal_transactions_complete AFTER INSERT ON journal_transactions
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_journal();
CREATE CONSTRAINT TRIGGER journal_lines_complete AFTER INSERT ON journal_lines
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION check_journal();

-- The platform's own accounts. A merchant's account is opened by its first posting.
INSERT INTO ledger_accounts (id, account_code, account_name, account_type, currency)
SELECT gen_random_uuid(), 'PROCESSOR_CLEARING:' || c, 'Owed to us by the processor, ' || c, 'ASSET', c
FROM unnest(ARRAY ['INR', 'USD', 'EUR', 'GBP', 'JPY']) AS c;

CREATE TABLE inbox_processed_events (
    consumer_name VARCHAR(120) NOT NULL,
    event_id      UUID         NOT NULL,
    processed_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_name, event_id)
);

-- "sequence" gives the publishing order. Order matters little here: every event of one operation
-- says the same.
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
