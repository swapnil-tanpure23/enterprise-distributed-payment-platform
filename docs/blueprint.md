# Enterprise-Grade Distributed Payment Processing Platform

## Complete Engineering Blueprint

**Version:** 1.0\
**Target stack:** Java 21, Spring Boot 3.x, Kafka, PostgreSQL, Redis,
AWS\
**Primary objective:** Learn production-grade backend engineering
through a realistic, failure-aware distributed system.\
**Scope:** Educational portfolio implementation. This is not a
production payment processor and must not handle real card data or real
money.

------------------------------------------------------------------------

# 1. Executive Summary

Build a distributed payment platform that accepts payment requests,
validates them, evaluates risk, executes a simulated payment against a
provider adapter, records immutable accounting entries, emits domain
events, and supports refunds, reconciliation, and operational recovery.

The platform is deliberately designed around difficult backend
engineering problems:

-   Preventing duplicate payment execution when clients retry.
-   Maintaining consistency between a relational database and Kafka.
-   Coordinating work across independently deployed services.
-   Handling partial failure, timeouts, retries, and duplicate event
    delivery.
-   Preserving an auditable financial ledger.
-   Reconciling internal records against an external provider's records.
-   Operating and observing a distributed system in the cloud.

The system should simulate payment-provider behavior. Do not integrate
real acquiring/banking rails in the initial build. Use tokenized fake
payment instruments and a deterministic provider simulator.

## 1.1 Outcomes

At completion, the repository should demonstrate:

1.  Clear service boundaries and independently deployable services.
2.  Reliable event publication using the transactional outbox pattern.
3.  At-least-once message consumption with idempotent business effects.
4.  Saga orchestration for payment workflows.
5.  Double-entry ledger invariants.
6.  Secure API design and secrets management.
7.  Repeatable infrastructure deployment.
8.  Automated unit, integration, contract, performance, and resilience
    tests.
9.  Operational dashboards, traces, logs, alerts, runbooks, and recovery
    procedures.
10. Documented architectural decisions and trade-offs.

## 1.2 Non-goals

Do not attempt these in the first version:

-   Real card processing, PCI cardholder-data storage, or real bank
    integrations.
-   Cryptocurrency, multi-currency FX conversion, lending, or settlement
    rails.
-   Kubernetes before the system is proven on a simpler runtime.
-   Exactly-once end-to-end processing claims. Kafka transactions do not
    make arbitrary database and external-provider side effects globally
    exactly once.
-   Prematurely splitting every domain concept into its own
    microservice.

------------------------------------------------------------------------

# 2. Product Requirements

## 2.1 Actors

  -----------------------------------------------------------------------
  Actor                               Capabilities
  ----------------------------------- -----------------------------------
  Customer                            Create payment, retrieve status,
                                      request cancellation/refund where
                                      permitted

  Merchant                            Create payment intents, query
                                      transactions, request refunds,
                                      receive webhooks

  Operations analyst                  Search payments, inspect failures,
                                      initiate approved
                                      replay/reconciliation

  Risk analyst                        Review flagged transactions and
                                      manage risk rules

  Finance operator                    Run reconciliation and inspect
                                      ledger discrepancies

  Platform administrator              Manage merchant configuration,
                                      users, roles, limits, and system
                                      configuration
  -----------------------------------------------------------------------

Use seeded test identities and role-based access. Administrative actions
must be audited.

## 2.2 Functional requirements

### Merchant and identity

-   Register merchants with unique merchant identifiers.
-   Store merchant configuration, status, API credentials as hashes, and
    allowed webhook destinations.
-   Support roles: `MERCHANT_ADMIN`, `MERCHANT_OPERATOR`, `OPS_ANALYST`,
    `RISK_ANALYST`, `FINANCE_ANALYST`, `PLATFORM_ADMIN`.
-   Rotate and revoke API credentials.
-   Never store raw passwords or API secrets.

### Payment lifecycle

-   Create a payment intent with amount, currency, merchant reference,
    and a tokenized test payment method.
-   Require an idempotency key for payment creation.
-   Validate amount, currency, merchant status, limits, and request
    schema.
-   Return a stable payment identifier and current state.
-   Support asynchronous processing and status polling.
-   Support cancellation only before an irreversible processing
    boundary.
-   Support full and partial refunds, subject to remaining refundable
    amount.
-   Expose a transaction history and state-transition history.

### Risk evaluation

-   Evaluate configurable rules: velocity, amount threshold, blocked
    test instrument, merchant risk status, and suspicious repeated
    attempts.
-   Return `APPROVE`, `REVIEW`, or `DECLINE`.
-   Persist rule version and decision reason codes.
-   Keep the risk engine deterministic for reproducible tests.

### Payment execution

-   Use a provider adapter interface.
-   Include a fake provider simulator that can return approved,
    declined, timed out, unknown, and transient-error outcomes.
-   Never assume a timeout means a provider did not execute the payment.
-   Support provider idempotency references.
-   Store provider references and normalized response codes, not
    sensitive instrument data.

### Ledger

-   Record every financial movement using immutable, balanced
    double-entry journal entries.
-   Each journal transaction must have debits equal to credits.
-   Never update or delete posted journal lines. Correct mistakes using
    compensating entries.
-   Provide account balances derived from journal entries or a carefully
    maintained, reconcilable projection.
-   Record currency on every journal line; do not net different
    currencies.

### Refunds

-   Create refund requests with idempotency.
-   Enforce
    `sum(successful refunds) + pending refund exposure <= captured amount`.
-   Process refunds asynchronously through the provider adapter.
-   Record refund ledger movements only when the business state warrants
    it.
-   Support provider timeout and later status resolution.

### Webhooks and notifications

-   Deliver signed merchant webhooks for payment/refund state changes.
-   Retry transient delivery failures with bounded exponential backoff
    and jitter.
-   Persist delivery attempts and response codes.
-   Support merchant endpoint verification and secret rotation.
-   Provide a webhook replay operation with authorization and audit
    logging.
-   Do not make payment processing depend on webhook availability.

### Reconciliation

-   Import simulated provider settlement/transaction files from S3.
-   Match provider rows to internal payments/refunds using provider
    reference, amount, currency, and date.
-   Classify matched, missing-internal, missing-provider,
    amount-mismatch, duplicate-provider-row, and unresolved records.
-   Produce a reconciliation report and exception queue.
-   Make imports idempotent by file checksum and provider row identity.

### Operations

-   Search by payment ID, merchant reference, provider reference,
    correlation ID, and time range.
-   Inspect event processing status and retry/DLQ metadata.
-   Provide safe replay tooling that does not bypass idempotency.
-   Maintain audit trails for privileged actions.

## 2.3 Non-functional requirements

These are initial engineering targets for the local benchmark; validate
and adjust them through load tests rather than treating them as
universal guarantees.

  -----------------------------------------------------------------------
  Area                                Initial target
  ----------------------------------- -----------------------------------
  Availability objective              Design for 99.9% monthly service
                                      availability in the deployed
                                      learning environment

  API latency                         p95 under 250 ms for synchronous
                                      read/create-acceptance paths,
                                      excluding async completion

  Throughput                          Sustain 100 requests/second in a
                                      repeatable test profile; scale test
                                      to 500 RPS

  Durability                          Accepted payment intent and its
                                      outbox event commit atomically

  Event delivery                      At-least-once; consumers must be
                                      idempotent

  Recovery                            Document RPO/RTO assumptions and
                                      test restore/recovery

  Security                            TLS in transit, encryption at rest,
                                      least-privilege IAM, secrets
                                      outside source control

  Auditability                        Immutable journal and append-only
                                      business audit records

  Observability                       Metrics, structured logs,
                                      distributed traces, correlation IDs

  Scalability                         Stateless API replicas;
                                      independently scalable consumers

  Maintainability                     Explicit ownership, versioned
                                      contracts, automated checks,
                                      architecture decisions
  -----------------------------------------------------------------------

### Consistency and correctness invariants

These are more important than raw throughput:

1.  One merchant + one idempotency key + same request fingerprint maps
    to one logical operation.
2.  Reusing an idempotency key with a different request body returns a
    conflict.
3.  A posted journal transaction balances per currency.
4.  Posted journal entries are immutable.
5.  A payment cannot be captured more than once for the same capture
    operation.
6.  Successful refunds cannot exceed captured amount.
7.  Duplicate Kafka messages cannot duplicate business effects.
8.  An outbox event is not marked published before the broker
    acknowledges it.
9.  A provider timeout is an `UNKNOWN` outcome until resolved; do not
    blindly submit a new provider operation.
10. A terminal state cannot transition back to a non-terminal state
    without an explicit compensating/new operation.

------------------------------------------------------------------------

# 3. Domain Model and State Machines

## 3.1 Payment states

Suggested states:

-   `CREATED`
-   `VALIDATING`
-   `PENDING_RISK`
-   `PENDING_PROCESSOR`
-   `PROCESSING_UNKNOWN`
-   `AUTHORIZED`
-   `CAPTURED`
-   `DECLINED`
-   `CANCELLED`
-   `FAILED_REQUIRES_REVIEW`
-   `PARTIALLY_REFUNDED`
-   `REFUNDED`

Keep authorization and capture distinct, even if the simulator initially
performs a combined sale. A payment lifecycle should not conflate a
provider's authorization with the movement of funds.

Example high-level transitions:

``` text
CREATED
  -> VALIDATING
  -> PENDING_RISK
      -> DECLINED
      -> PENDING_PROCESSOR
          -> AUTHORIZED
          -> CAPTURED
          -> DECLINED
          -> PROCESSING_UNKNOWN
                -> AUTHORIZED / CAPTURED / DECLINED
  -> CANCELLED (only before provider execution boundary)

CAPTURED
  -> PARTIALLY_REFUNDED
  -> REFUNDED
```

Implement transitions in a domain service using an explicit transition
policy. Reject illegal transitions with a domain error. Persist
transition history.

## 3.2 Refund states

`REQUESTED -> PENDING_PROCESSOR -> SUCCEEDED | DECLINED | PROCESSING_UNKNOWN -> RESOLVED`

Partial refunds are separate entities. Do not overwrite the original
payment amount or original payment status to represent a refund.

## 3.3 Money representation

-   Store amount as integer minor units (`BIGINT`), e.g. INR 125.50
    becomes 12550 paise.
-   Store ISO currency code separately.
-   Never use `float` or `double` for money.
-   Use a currency metadata table or controlled enum for supported
    currencies and exponent.
-   Validate currency exponent and amount bounds at API boundary.

------------------------------------------------------------------------

# 4. Architecture

## 4.1 Recommended service decomposition

Start with six business services plus shared infrastructure. Each
service owns its schema/database boundary. In a learning deployment,
multiple PostgreSQL databases may run on one RDS instance, but each
service must use a separate database/schema owner and credentials. No
cross-service table reads or writes.

  -----------------------------------------------------------------------
  Service                 Owns                    Main responsibilities
  ----------------------- ----------------------- -----------------------
  API Gateway / BFF       No business data        Authentication
                                                  enforcement, routing,
                                                  rate limits, request
                                                  IDs

  Merchant Service        Merchant DB             Merchant profile,
                                                  credentials metadata,
                                                  limits, webhook
                                                  configuration

  Payment Service         Payment DB              Payment intent,
                                                  lifecycle, idempotency,
                                                  saga orchestration

  Risk Service            Risk DB                 Rules, risk decisions,
                                                  velocity projections

  Processor Adapter       Processor DB            Provider abstraction,
  Service                                         provider operation
                                                  state, simulator

  Ledger Service          Ledger DB               Accounts, journal
                                                  transactions, journal
                                                  lines, balance
                                                  projections

  Refund Service          Refund DB               Refund lifecycle and
                                                  refund orchestration

  Notification Service    Notification DB         Webhook subscriptions,
                                                  delivery queue, retries

  Reconciliation Service  Reconciliation DB       File imports, matching,
                                                  exception cases
  -----------------------------------------------------------------------

**Pragmatic option:** In the first milestone, keep refunds inside
Payment Service and extract only after the boundaries are clear. Do not
create a service merely to increase service count.

## 4.2 High-level architecture

``` text
 Merchant / Test Client
          |
       HTTPS
          |
   AWS ALB / WAF
          |
     API Gateway
          |
   +------+------------------------------+
   |             |             |         |
Merchant API  Payment API  Query API  Ops API
                  |
             Payment DB
                  |
          Transactional Outbox
                  |
             Outbox Relay
                  |
              Kafka (MSK)
                  |
    +-------------+-------------------+
    |             |          |        |
 Risk Service  Processor   Ledger  Notification
    |           Adapter      Service  Service
    |             |          |        |
 Risk DB      Provider DB  Ledger DB  Notify DB
                  |
           Provider Simulator

 S3 -> Reconciliation Service -> Reconciliation DB
```

## 4.3 Communication rules

Use synchronous REST for: - Client request acceptance and validation. -
Read/query APIs where an immediate response is required. - Internal
calls only when the caller truly needs an immediate answer and the
dependency's availability is acceptable.

Use Kafka for: - Payment lifecycle events. - Risk evaluation
requests/results. - Processor operation requests/results. - Ledger
posting requests/results. - Webhook delivery requests. - Reconciliation
and operational events.

Rules: - Never hold a database transaction open while waiting for Kafka
or another service. - Never call multiple services synchronously in a
long chain for a payment. - Define timeouts for every HTTP client. - Use
event-driven progression for long-running workflows. - Treat all event
consumers as at-least-once. - Version event schemas and define
compatibility policy.

## 4.4 Saga choice

Use **orchestration** for the payment lifecycle because payment state
transitions, timeouts, and operational recovery need a central view.

Payment Service owns the saga state and emits commands/events: 1.
`PaymentRequested` 2. `RiskEvaluationRequested` 3. Risk publishes
`RiskEvaluationCompleted` 4. Payment Service decides whether to
continue. 5. `ProcessorOperationRequested` 6. Processor Adapter
publishes `ProcessorOperationCompleted` 7. Payment Service requests
ledger posting after a successful capture. 8. Ledger publishes
`LedgerPostingCompleted`. 9. Payment Service moves to final state and
emits `PaymentCaptured` or an appropriate failure event.

The orchestrator must persist each step and its outcome. It must be
restartable from database state. Do not keep saga state only in memory.

## 4.5 Consistency model

-   Payment Service is authoritative for payment lifecycle state.
-   Processor Adapter is authoritative for provider operation state and
    references.
-   Ledger Service is authoritative for accounting journal.
-   Risk Service is authoritative for risk decisions.
-   Reconciliation Service owns match outcomes and exceptions.
-   Other services maintain projections from events.
-   Eventual consistency is expected across read models; expose
    `PENDING` states clearly.

------------------------------------------------------------------------

# 5. Low-Level Design

## 5.1 Layering inside each Spring Boot service

Use a hexagonal / ports-and-adapters structure:

``` text
com.example.payment
├── domain
│   ├── model
│   ├── event
│   ├── policy
│   ├── exception
│   └── port
├── application
│   ├── command
│   ├── query
│   ├── service
│   └── port
├── adapter
│   ├── inbound
│   │   ├── rest
│   │   └── kafka
│   └── outbound
│       ├── persistence
│       ├── kafka
│       ├── http
│       └── provider
├── config
└── PaymentApplication.java
```

Guidelines: - Domain layer must not depend on Spring, JPA, Kafka, or AWS
SDK. - Application layer coordinates use cases and transactions. -
Inbound adapters translate HTTP/Kafka messages into application
commands. - Outbound adapters implement ports. - Keep JPA entities
separate from domain objects where the model is non-trivial. - Avoid a
giant `common` library. Share only stable primitives and event-contract
artifacts; do not share business logic across services.

## 5.2 Payment API design

Base path: `/api/v1`

### Create payment

`POST /payments`

Headers: - `Authorization: Bearer <token>` or merchant API credential
through a dedicated authentication scheme. -
`Idempotency-Key: <opaque-key>` -
`X-Correlation-Id: <optional-client-id>`

Example request:

``` json
{
  "merchantReference": "ORDER-2026-00091",
  "amount": 12550,
  "currency": "INR",
  "paymentMethodToken": "tok_test_visa_approved",
  "captureMode": "AUTOMATIC",
  "description": "Order payment"
}
```

Example response (`202 Accepted`):

``` json
{
  "paymentId": "pay_01JEXAMPLE",
  "status": "PENDING_RISK",
  "amount": 12550,
  "currency": "INR",
  "createdAt": "2026-12-24T12:00:00Z",
  "statusUrl": "/api/v1/payments/pay_01JEXAMPLE"
}
```

Return `202 Accepted` because the payment is accepted for asynchronous
processing, not necessarily captured.

### Retrieve payment

`GET /payments/{paymentId}`

### List payments

`GET /payments?merchantReference=&status=&createdFrom=&createdTo=&cursor=&limit=`

Use cursor pagination for large datasets. Enforce merchant scoping in
the query, not only in controller logic.

### Cancel payment

`POST /payments/{paymentId}/cancel`

Require idempotency and validate the current state.

### Create refund

`POST /payments/{paymentId}/refunds`

``` json
{
  "amount": 2500,
  "reason": "CUSTOMER_REQUEST"
}
```

### Error contract

Use RFC 9457 Problem Details (`application/problem+json`) with stable
machine-readable error codes: - `IDEMPOTENCY_KEY_REUSED` -
`PAYMENT_NOT_FOUND` - `INVALID_STATE_TRANSITION` -
`AMOUNT_EXCEEDS_REFUNDABLE` - `MERCHANT_SUSPENDED` -
`RATE_LIMIT_EXCEEDED` - `DEPENDENCY_UNAVAILABLE`

Never expose stack traces, SQL errors, provider secrets, or internal
hostnames.

## 5.3 Idempotency design

Table key: `(merchant_id, idempotency_key)`.

Algorithm: 1. Validate request syntax and authenticate merchant. 2.
Canonicalize the semantically relevant request fields. 3. Compute
SHA-256 request fingerprint. 4. Start DB transaction. 5. Attempt insert
of idempotency record with unique constraint. 6. If inserted, create
payment and outbox event in the same transaction. 7. If conflict, load
existing record: - Same fingerprint: return original response/payment
reference. - Different fingerprint: return `409 IDEMPOTENCY_KEY_REUSED`.
8. Commit. 9. Return the stored response representation.

Define a retention policy. Do not delete idempotency records while a
payment or retry window can still be active. Use a cleanup job only
after the documented retention period and only for terminal operations.

For concurrency, rely on database unique constraints and transaction
isolation, not an in-memory map.

## 5.4 Transactional outbox

In the same local DB transaction: - Update aggregate state. - Insert
outbox row with event ID, aggregate ID, event type, schema version,
payload, timestamp.

A relay polls unpublished rows using `FOR UPDATE SKIP LOCKED`, publishes
to Kafka, waits for broker acknowledgement, then marks the row
published. If the relay crashes after Kafka acknowledges but before the
DB update, it may publish again. Consumers must deduplicate by
`event_id`.

Use bounded batches and monitor outbox age, row count, and publish
failures. Consider CDC with Debezium as an advanced alternative after
implementing polling relay.

## 5.5 Consumer idempotency

Each consumer has an `inbox_processed_events` table: - `consumer_name` -
`event_id` - `processed_at` - optional `payload_hash`

Within one DB transaction: 1. Insert `(consumer_name, event_id)` with a
unique constraint. 2. If duplicate, acknowledge and skip. 3. Apply
business state change. 4. Insert any resulting outbox events. 5. Commit.
6. Acknowledge Kafka offset only after successful commit.

Do not acknowledge before the DB commit. Configure bounded retries and a
DLQ for poison messages. A DLQ message must preserve original topic,
partition, offset, event ID, error category, and first/last failure
timestamps.

## 5.6 Provider adapter and ambiguous outcomes

Define a port:

``` java
public interface PaymentProvider {
    ProviderResult authorize(ProviderPaymentCommand command);
    ProviderResult capture(ProviderCaptureCommand command);
    ProviderResult refund(ProviderRefundCommand command);
    ProviderLookupResult lookup(String providerReference);
}
```

Use a provider idempotency reference derived from the internal operation
ID, not a random value per retry.

Important: - A connection timeout after request transmission is
ambiguous. - Persist operation state as `UNKNOWN`. - Query provider
status using the stable provider operation reference. - Retry submission
only if the provider's documented semantics make that safe. - The fake
provider must simulate "processed but response lost".

## 5.7 Ledger design

Use a double-entry model. Example for a captured payment of INR 125.50:

-   Debit: processor clearing receivable 12,550 paise.
-   Credit: merchant payable 12,550 paise.

When a fee is modeled: - Debit: merchant payable for the fee. - Credit:
platform fee revenue.

The exact accounting policy is illustrative and must be reviewed before
any real financial use.

Posting transaction: 1. Validate journal has at least two lines. 2.
Group by currency and assert total debits equal total credits. 3. Insert
journal header and lines in one transaction. 4. Enforce unique
`source_operation_id` to prevent duplicate posting. 5. Append audit
metadata. 6. Publish `LedgerPostingCompleted` via outbox.

Use immutable posted entries. For a correction, create a reversing
journal and a new correct journal. A balance table may be used as a
projection, but it must be rebuildable from journal lines and
periodically reconciled.

------------------------------------------------------------------------

# 6. Database Design

Use PostgreSQL. UUIDs or ULIDs are acceptable; choose one consistently.
The examples below use UUIDs for clarity. Use UTC `TIMESTAMPTZ` for
timestamps. Add `created_at`, `updated_at`, and version columns where
appropriate.

## 6.1 Payment Service schema

``` sql
CREATE TABLE payments (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL,
    merchant_reference VARCHAR(120) NOT NULL,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency CHAR(3) NOT NULL,
    payment_method_token_ref VARCHAR(160) NOT NULL,
    capture_mode VARCHAR(20) NOT NULL,
    status VARCHAR(40) NOT NULL,
    provider_reference VARCHAR(160),
    failure_code VARCHAR(80),
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (merchant_id, merchant_reference, id)
);

CREATE INDEX idx_payments_merchant_created
    ON payments (merchant_id, created_at DESC, id DESC);
CREATE INDEX idx_payments_status_created
    ON payments (status, created_at);

CREATE TABLE payment_state_transitions (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payments(id),
    from_status VARCHAR(40),
    to_status VARCHAR(40) NOT NULL,
    reason_code VARCHAR(80),
    correlation_id VARCHAR(100),
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_payment_transitions_payment_time
    ON payment_state_transitions (payment_id, occurred_at);

CREATE TABLE idempotency_records (
    merchant_id UUID NOT NULL,
    idempotency_key VARCHAR(160) NOT NULL,
    request_fingerprint CHAR(64) NOT NULL,
    resource_id UUID NOT NULL,
    response_status INT NOT NULL,
    response_body JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ,
    PRIMARY KEY (merchant_id, idempotency_key)
);

CREATE TABLE payment_sagas (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL UNIQUE REFERENCES payments(id),
    current_step VARCHAR(60) NOT NULL,
    saga_status VARCHAR(30) NOT NULL,
    step_data JSONB NOT NULL DEFAULT '{}'::jsonb,
    started_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    version BIGINT NOT NULL DEFAULT 0
);

CREATE TABLE outbox_events (
    id UUID PRIMARY KEY,
    aggregate_type VARCHAR(80) NOT NULL,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(120) NOT NULL,
    schema_version INT NOT NULL,
    partition_key VARCHAR(160) NOT NULL,
    payload JSONB NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    published_at TIMESTAMPTZ,
    publish_attempts INT NOT NULL DEFAULT 0,
    last_error TEXT
);

CREATE INDEX idx_outbox_unpublished
    ON outbox_events (created_at)
    WHERE published_at IS NULL;

CREATE TABLE inbox_processed_events (
    consumer_name VARCHAR(120) NOT NULL,
    event_id UUID NOT NULL,
    processed_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer_name, event_id)
);
```

For merchant reference uniqueness, decide whether the business rule is
unique per merchant. If so, add
`UNIQUE (merchant_id, merchant_reference)` rather than the illustrative
triple key above. The reference may be reused only if product
requirements explicitly allow it.

## 6.2 Merchant Service schema

``` sql
CREATE TABLE merchants (
    id UUID PRIMARY KEY,
    external_reference VARCHAR(120) NOT NULL UNIQUE,
    legal_name VARCHAR(200) NOT NULL,
    display_name VARCHAR(160) NOT NULL,
    status VARCHAR(30) NOT NULL,
    default_currency CHAR(3),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE merchant_credentials (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL REFERENCES merchants(id),
    credential_prefix VARCHAR(24) NOT NULL,
    secret_hash VARCHAR(255) NOT NULL,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ
);

CREATE TABLE merchant_limits (
    merchant_id UUID PRIMARY KEY REFERENCES merchants(id),
    per_transaction_limit_minor BIGINT NOT NULL,
    daily_limit_minor BIGINT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE merchant_webhook_endpoints (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL REFERENCES merchants(id),
    endpoint_url TEXT NOT NULL,
    secret_reference VARCHAR(200) NOT NULL,
    status VARCHAR(20) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

Store webhook signing secrets in Secrets Manager, not plaintext in the
database. Store only a reference.

## 6.3 Risk Service schema

``` sql
CREATE TABLE risk_rules (
    id UUID PRIMARY KEY,
    rule_key VARCHAR(100) NOT NULL,
    rule_version INT NOT NULL,
    enabled BOOLEAN NOT NULL,
    rule_config JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (rule_key, rule_version)
);

CREATE TABLE risk_decisions (
    id UUID PRIMARY KEY,
    payment_id UUID NOT NULL UNIQUE,
    decision VARCHAR(20) NOT NULL,
    score INT,
    reason_codes JSONB NOT NULL,
    rule_set_version VARCHAR(80) NOT NULL,
    decided_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE merchant_velocity_buckets (
    merchant_id UUID NOT NULL,
    bucket_start TIMESTAMPTZ NOT NULL,
    payment_count BIGINT NOT NULL,
    amount_minor BIGINT NOT NULL,
    currency CHAR(3) NOT NULL,
    PRIMARY KEY (merchant_id, bucket_start, currency)
);
```

Velocity counters may be maintained in Redis for fast decisions, but
retain a durable event-derived or database-backed recovery strategy.
Redis data loss must not silently reset a critical risk control.

## 6.4 Processor Adapter schema

``` sql
CREATE TABLE provider_operations (
    id UUID PRIMARY KEY,
    internal_operation_id UUID NOT NULL UNIQUE,
    payment_id UUID NOT NULL,
    operation_type VARCHAR(30) NOT NULL,
    provider_name VARCHAR(60) NOT NULL,
    provider_idempotency_key VARCHAR(160) NOT NULL,
    provider_reference VARCHAR(160),
    status VARCHAR(30) NOT NULL,
    response_code VARCHAR(80),
    request_metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    response_metadata JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (provider_name, provider_idempotency_key)
);
```

Do not store PAN, CVV, track data, or real card credentials. The test
token is a simulator-only reference.

## 6.5 Ledger Service schema

``` sql
CREATE TABLE ledger_accounts (
    id UUID PRIMARY KEY,
    account_code VARCHAR(80) NOT NULL UNIQUE,
    account_name VARCHAR(160) NOT NULL,
    account_type VARCHAR(30) NOT NULL,
    owner_reference UUID,
    currency CHAR(3) NOT NULL,
    status VARCHAR(20) NOT NULL
);

CREATE TABLE journal_transactions (
    id UUID PRIMARY KEY,
    source_operation_id UUID NOT NULL UNIQUE,
    transaction_type VARCHAR(60) NOT NULL,
    description VARCHAR(240),
    status VARCHAR(20) NOT NULL,
    posted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE journal_lines (
    id UUID PRIMARY KEY,
    journal_transaction_id UUID NOT NULL REFERENCES journal_transactions(id),
    account_id UUID NOT NULL REFERENCES ledger_accounts(id),
    currency CHAR(3) NOT NULL,
    debit_minor BIGINT NOT NULL DEFAULT 0 CHECK (debit_minor >= 0),
    credit_minor BIGINT NOT NULL DEFAULT 0 CHECK (credit_minor >= 0),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CHECK (
      (debit_minor > 0 AND credit_minor = 0)
      OR (credit_minor > 0 AND debit_minor = 0)
    )
);

CREATE INDEX idx_journal_lines_account
    ON journal_lines (account_id, created_at);

CREATE TABLE account_balance_projection (
    account_id UUID PRIMARY KEY REFERENCES ledger_accounts(id),
    currency CHAR(3) NOT NULL,
    balance_minor BIGINT NOT NULL,
    last_journal_id UUID,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
```

A normal SQL `CHECK` constraint cannot validate aggregate balance across
multiple rows. Enforce balanced posting in a transaction in the Ledger
domain/application layer and consider a deferred constraint trigger for
additional database-level protection. Add periodic invariant checks.

## 6.6 Notification Service schema

``` sql
CREATE TABLE webhook_deliveries (
    id UUID PRIMARY KEY,
    merchant_id UUID NOT NULL,
    endpoint_id UUID NOT NULL,
    event_id UUID NOT NULL,
    event_type VARCHAR(120) NOT NULL,
    payload JSONB NOT NULL,
    status VARCHAR(24) NOT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ,
    last_http_status INT,
    last_error_code VARCHAR(80),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    delivered_at TIMESTAMPTZ,
    UNIQUE (endpoint_id, event_id)
);

CREATE INDEX idx_webhook_due
    ON webhook_deliveries (next_attempt_at)
    WHERE status IN ('PENDING', 'RETRY');
```

## 6.7 Reconciliation Service schema

``` sql
CREATE TABLE reconciliation_files (
    id UUID PRIMARY KEY,
    provider_name VARCHAR(60) NOT NULL,
    s3_object_key TEXT NOT NULL,
    file_checksum CHAR(64) NOT NULL,
    status VARCHAR(24) NOT NULL,
    imported_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (provider_name, file_checksum)
);

CREATE TABLE reconciliation_rows (
    id UUID PRIMARY KEY,
    file_id UUID NOT NULL REFERENCES reconciliation_files(id),
    provider_row_reference VARCHAR(160) NOT NULL,
    provider_reference VARCHAR(160),
    amount_minor BIGINT NOT NULL,
    currency CHAR(3) NOT NULL,
    provider_status VARCHAR(40) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL,
    match_status VARCHAR(40) NOT NULL,
    internal_payment_id UUID,
    exception_reason VARCHAR(120),
    UNIQUE (file_id, provider_row_reference)
);
```

------------------------------------------------------------------------

# 7. Kafka Design

## 7.1 Topic catalogue

Use a consistent naming convention: `<domain>.<entity>.<event>.v<major>`
or `<domain>.<event>.v<major>`. Keep commands and facts distinguishable.

  -----------------------------------------------------------------------------------
  Topic                        Key                Producer          Consumer
  ---------------------------- ------------------ ----------------- -----------------
  `payment.commands.v1`        paymentId          Payment           Processor /
                                                                    workflow

  `payment.events.v1`          paymentId          Payment           Notification,
                                                                    reporting

  `risk.commands.v1`           paymentId          Payment           Risk

  `risk.events.v1`             paymentId          Risk              Payment

  `processor.commands.v1`      operationId        Payment           Processor Adapter

  `processor.events.v1`        operationId        Processor Adapter Payment

  `ledger.commands.v1`         operationId        Payment           Ledger

  `ledger.events.v1`           operationId        Ledger            Payment

  `refund.commands.v1`         refundId           Payment/Refund    Processor Adapter

  `refund.events.v1`           refundId           Processor Adapter Payment/Refund

  `notification.commands.v1`   deliveryId         Notification      Delivery workers

  `reconciliation.events.v1`   reconciliationId   Reconciliation    Ops/reporting

  `platform.dlq.v1`            originalKey        Consumers         Operations
                                                                    tooling
  -----------------------------------------------------------------------------------

In a mature implementation, separate DLQ topics by source topic and
consumer group to avoid mixed ownership and access policies.

## 7.2 Event envelope

Every event should use a standard envelope:

``` json
{
  "eventId": "7fda7b91-0e8f-4c0a-b71b-6f9e30d6f101",
  "eventType": "payment.created",
  "schemaVersion": 1,
  "occurredAt": "2026-12-24T12:00:00Z",
  "producer": "payment-service",
  "aggregateType": "Payment",
  "aggregateId": "f91a8e00-7d16-4c93-a4f4-13ec5d13a202",
  "correlationId": "corr-123",
  "causationId": null,
  "traceparent": "00-...",
  "data": {
    "paymentId": "f91a8e00-7d16-4c93-a4f4-13ec5d13a202",
    "merchantId": "2e5c...",
    "amountMinor": 12550,
    "currency": "INR"
  }
}
```

Never put secrets, raw credentials, full payment instrument data, or
unnecessary personal data in Kafka messages.

## 7.3 Example event contracts

### `payment.created`

``` json
{
  "eventId": "uuid",
  "eventType": "payment.created",
  "schemaVersion": 1,
  "occurredAt": "2026-12-24T12:00:00Z",
  "producer": "payment-service",
  "aggregateId": "payment-uuid",
  "correlationId": "corr-id",
  "data": {
    "paymentId": "payment-uuid",
    "merchantId": "merchant-uuid",
    "amountMinor": 12550,
    "currency": "INR",
    "captureMode": "AUTOMATIC"
  }
}
```

### `risk.evaluation.completed`

``` json
{
  "eventId": "uuid",
  "eventType": "risk.evaluation.completed",
  "schemaVersion": 1,
  "occurredAt": "2026-12-24T12:00:02Z",
  "producer": "risk-service",
  "aggregateId": "payment-uuid",
  "correlationId": "corr-id",
  "data": {
    "paymentId": "payment-uuid",
    "decision": "APPROVE",
    "reasonCodes": [],
    "ruleSetVersion": "2026-12"
  }
}
```

### `processor.operation.completed`

``` json
{
  "eventId": "uuid",
  "eventType": "processor.operation.completed",
  "schemaVersion": 1,
  "occurredAt": "2026-12-24T12:00:04Z",
  "producer": "processor-adapter",
  "aggregateId": "operation-uuid",
  "correlationId": "corr-id",
  "data": {
    "operationId": "operation-uuid",
    "paymentId": "payment-uuid",
    "outcome": "CAPTURED",
    "providerReference": "sim-provider-123",
    "providerResponseCode": "APPROVED"
  }
}
```

### `ledger.posting.completed`

``` json
{
  "eventId": "uuid",
  "eventType": "ledger.posting.completed",
  "schemaVersion": 1,
  "occurredAt": "2026-12-24T12:00:05Z",
  "producer": "ledger-service",
  "aggregateId": "journal-uuid",
  "correlationId": "corr-id",
  "data": {
    "journalId": "journal-uuid",
    "sourceOperationId": "operation-uuid",
    "currency": "INR",
    "balanced": true
  }
}
```

## 7.4 Partitioning and ordering

-   Key payment lifecycle events by `paymentId` to preserve per-payment
    partition ordering.
-   Key provider operation events by `operationId`.
-   Do not expect ordering across different topics.
-   Use aggregate version/sequence in events to detect stale or
    out-of-order updates.
-   Partition count is an operational decision. Start small locally;
    benchmark before increasing.
-   More partitions increase parallelism but also increase operational
    and ordering complexity.

## 7.5 Consumer configuration

-   Use explicit consumer groups per service and logical subscription.
-   Disable auto-commit; commit offsets after durable processing.
-   Configure bounded `max.poll.interval.ms`, `max.poll.records`, and
    processing timeouts based on workload.
-   Use retry topics or controlled retry with backoff for transient
    errors.
-   Route poison messages to a DLQ with error metadata.
-   Alert on consumer lag, DLQ growth, oldest unprocessed message, and
    retry rate.
-   Do not retry permanent validation/schema errors indefinitely.

## 7.6 Schema governance

Use AWS Glue Schema Registry or an independently operated compatible
registry. For local development, use a local registry or versioned JSON
Schema/Avro files in source control.

Rules: - Additive optional fields are generally safer than
renaming/removing fields. - Never silently change a field's meaning. -
Test producer/consumer compatibility in CI. - Include schema version in
event envelope. - Define deprecation windows and ownership. - Use Avro
or Protobuf for strongly governed contracts; JSON is acceptable
initially if schema validation is mandatory.

------------------------------------------------------------------------

# 8. Design Patterns and Engineering Practices

  -----------------------------------------------------------------------
  Pattern                 Where                   Why
  ----------------------- ----------------------- -----------------------
  Hexagonal Architecture  Every service           Isolate domain from
                                                  frameworks and
                                                  infrastructure

  DDD bounded contexts    Service boundaries      Clear ownership and
                                                  language

  Saga Orchestration      Payment lifecycle       Coordinate long-running
                                                  distributed workflow

  Transactional Outbox    Event-producing         Atomic DB state + event
                          services                intent

  Inbox / Idempotent      Kafka consumers         Deduplicate repeated
  Consumer                                        deliveries

  Repository              Persistence adapters    Isolate data access

  Strategy                Risk rules / provider   Swap
                          selection               algorithms/providers

  Adapter                 Provider integrations   Normalize external
                                                  provider APIs

  State Machine           Payment/refund          Enforce legal
                          lifecycle               transitions

  Circuit Breaker         Remote calls            Stop repeated calls to
                                                  failing dependencies

  Bulkhead                Worker pools / HTTP     Isolate resource
                          clients                 exhaustion

  Retry with Backoff +    Transient failures      Avoid synchronized
  Jitter                                          retry storms

  CQRS (selectively)      Read-heavy payment      Separate query
                          search                  projection from write
                                                  model

  Specification           Search and risk rules   Compose business
                                                  predicates

  Factory                 Provider adapter        Encapsulate provider
                          selection               construction

  Anti-corruption layer   Provider boundary       Protect domain from
                                                  provider-specific
                                                  models
  -----------------------------------------------------------------------

Avoid pattern theatre. Each pattern must solve a named problem and have
tests proving the behavior.

## 8.1 Resilience defaults

-   Set connection, response, and total request timeouts explicitly.
-   Retry only safe/idempotent operations or operations with provider
    idempotency guarantees.
-   Use exponential backoff with jitter and a maximum attempt/time
    budget.
-   Apply circuit breakers to remote calls; do not use them as a
    substitute for timeouts.
-   Use bulkheads to isolate provider calls from API request threads.
-   Bound queues and worker pools.
-   Apply rate limits per merchant and per endpoint.
-   Fail closed for security and critical risk controls where
    appropriate; define exceptions explicitly.
-   Use graceful shutdown and stop Kafka polling before terminating
    workers.

------------------------------------------------------------------------

# 9. Security Architecture

This project is educational, but security controls should be real
engineering work.

## 9.1 Identity and access

-   Use OAuth 2.0/OIDC with a local identity provider for operator/user
    authentication.
-   Use scoped merchant API credentials for server-to-server calls.
-   Hash API secrets with a suitable one-way password-hashing function;
    show the secret only once at creation.
-   Authorize every resource by merchant ownership, not merely by
    knowing a UUID.
-   Enforce least privilege for operator roles.
-   Require MFA for privileged production-like admin access if supported
    by the chosen identity provider.
-   Audit credential rotation, refunds, replay, manual resolution, and
    configuration changes.

## 9.2 Application security

-   TLS for all external and internal network paths where practical.
-   Validate inputs at boundaries and enforce request-size limits.
-   Use parameterized SQL/JPA queries.
-   Protect against SSRF in webhook delivery: block private, loopback,
    link-local, and metadata-service addresses; validate DNS resolution
    and redirects; re-check resolved addresses to mitigate DNS
    rebinding.
-   Restrict webhook destinations to approved HTTPS URLs.
-   Sign webhooks using HMAC-SHA256 with timestamp and replay window.
-   Redact secrets and sensitive values from logs and traces.
-   Add dependency scanning, SAST, container scanning, and SBOM
    generation.
-   Use restrictive CORS policies.
-   Apply security headers at the edge.
-   Never store real PAN/CVV. Use provider token references only.

## 9.3 AWS security

-   Private subnets for application tasks, databases, and MSK.
-   Public ingress only through ALB/WAF.
-   Separate task roles per service.
-   No long-lived AWS access keys in containers or CI.
-   Secrets Manager for database credentials and webhook signing
    secrets.
-   KMS encryption for RDS, S3, MSK where supported, EBS, and secrets.
-   S3 bucket block-public-access enabled; use bucket policies and
    narrowly scoped task roles.
-   VPC endpoints for S3, ECR, CloudWatch, and Secrets Manager where
    appropriate.
-   CloudTrail enabled for account activity.
-   GuardDuty and Security Hub where available.
-   Use separate AWS accounts/environments for sandbox and
    production-like deployment.

------------------------------------------------------------------------

# 10. AWS Infrastructure Blueprint

## 10.1 Recommended first cloud deployment

Use ECS Fargate rather than starting with EKS. It teaches container
orchestration, networking, IAM, deployment, health checks, scaling, and
operations without adding Kubernetes complexity prematurely.

``` text
Internet
   |
Route 53
   |
AWS WAF
   |
Application Load Balancer (public subnets)
   |
ECS Fargate services (private application subnets)
   |        |          |
Payment   Risk     Notification ...
   |        |          |
   +--------+----------+
            |
      Amazon MSK
            |
      Private subnets
            |
     Amazon RDS PostgreSQL
            |
      S3 (private buckets)

CloudWatch / X-Ray or OpenTelemetry backend
Secrets Manager / KMS
ECR / CodeDeploy or ECS rolling deployment
```

## 10.2 AWS component mapping

  Requirement            AWS service
  ---------------------- ---------------------------------------------
  Container registry     ECR
  Container runtime      ECS Fargate
  Ingress                ALB
  Edge protection        AWS WAF
  DNS                    Route 53
  Relational database    RDS PostgreSQL
  Kafka                  Amazon MSK
  Cache                  ElastiCache Redis
  Object storage         S3
  Secrets                Secrets Manager
  Encryption keys        KMS
  Logs and metrics       CloudWatch
  Tracing                OpenTelemetry with X-Ray-compatible backend
  Notifications/alerts   SNS / CloudWatch Alarms
  Configuration          SSM Parameter Store
  IaC                    Terraform
  CI/CD                  GitHub Actions with OIDC

## 10.3 Network design

Create a VPC across at least two Availability Zones: - Public subnets:
ALB and NAT gateways if needed. - Private application subnets: ECS
tasks. - Private data subnets: RDS and MSK. - Security groups allow only
required paths. - Do not expose RDS or MSK publicly. - Use NAT or VPC
endpoints for outbound dependencies. - Consider NAT gateway cost; for a
learning environment, schedule nonessential resources to stop or destroy
them when not in use.

## 10.4 ECS service design

Each microservice: - Has its own task definition, task role, CPU/memory
limits, health checks, and deployment configuration. - Runs at least two
tasks across AZs for a high-availability target, subject to budget. -
Exposes liveness and readiness endpoints separately. - Uses graceful
shutdown and termination handling. - Scales based on CPU/memory and
service-specific signals such as Kafka lag or queue depth. - Uses
deployment circuit breaker and automatic rollback. - Does not rely on
local disk for durable state.

## 10.5 Database operations

-   Enable RDS backups and point-in-time recovery.
-   Use Multi-AZ for production-like availability if budget allows.
-   Use connection pooling with bounded pool sizes.
-   Apply schema migrations with Flyway.
-   Use separate DB users per service.
-   Monitor connections, CPU, storage, locks, slow queries, and replica
    lag if read replicas are introduced.
-   Test restore to a separate instance; backups are not proven until
    restore is tested.

## 10.6 S3 design

Buckets/prefixes: - `reconciliation-input/` -
`reconciliation-processed/` - `reconciliation-archive/` - `reports/`

Controls: - Block public access. - Enable versioning where useful. -
Apply lifecycle transitions/expiration based on retention
requirements. - Use SSE-KMS where appropriate. - Validate file checksum,
size, schema, and content before processing. - Treat uploaded files as
untrusted input. - Use presigned URLs only when necessary and with short
expiration. - Never put secrets or card data in reconciliation files.

## 10.7 Cost discipline

Managed MSK, NAT gateways, Multi-AZ RDS, and always-on ECS services can
become expensive. Build and validate locally first. For cloud
learning: - Deploy one environment at a time. - Use small non-production
instance sizes. - Set AWS Budgets and billing alerts before
provisioning. - Use Terraform destroy for disposable environments. -
Keep stateful data only where intentionally needed. - Do not leave MSK
or NAT gateways running unintentionally.

------------------------------------------------------------------------

# 11. Observability and Operations

## 11.1 Logging

Use structured JSON logs with: - `timestamp` - `level` - `service` -
`environment` - `traceId` - `spanId` - `correlationId` - `paymentId`
where safe - `eventId` - `operation` - `errorCode`

Never log authorization headers, API secrets, raw payment tokens, or
unnecessary personal information.

## 11.2 Metrics

### API

-   Request rate by route/status.
-   p50/p95/p99 latency.
-   4xx/5xx rates.
-   Rate-limit rejections.
-   Authentication failures.

### Kafka

-   Consumer lag by group/topic/partition.
-   Records consumed/produced.
-   Retry and DLQ counts.
-   Oldest event age.
-   Outbox unpublished count and oldest age.

### Payments

-   Created/approved/declined/unknown/captured counts.
-   Time from creation to terminal state.
-   Provider timeout rate.
-   Duplicate idempotency request rate.
-   Saga age and stuck saga count.

### Ledger

-   Posting success/failure.
-   Duplicate source operation attempts.
-   Unbalanced journal rejection count.
-   Projection-to-journal discrepancy.

### Reconciliation

-   File import duration.
-   Match rate.
-   Exception count by category.
-   Unresolved exception age.

## 11.3 Distributed tracing

Instrument HTTP and Kafka propagation with OpenTelemetry: - Propagate
W3C `traceparent`. - Create spans for API acceptance, DB transaction,
outbox publish, consumer processing, provider call, and ledger
posting. - Link asynchronous spans when parent/child semantics do not
fit. - Do not put sensitive data in span attributes.

## 11.4 Alerts and runbooks

Create alerts for: - Elevated 5xx or latency. - Provider timeout
spike. - Payment saga stuck beyond threshold. - Kafka consumer lag above
threshold. - DLQ growth. - Outbox oldest age above threshold. - RDS
storage/connection saturation. - Reconciliation exceptions spike. -
Ledger invariant check failure.

Each alert must link to a runbook with: 1. Impact and symptoms. 2.
Dashboards to inspect. 3. Safe diagnostic queries. 4. Mitigation steps.
5. Conditions for replay/reprocessing. 6. Escalation and recovery
validation.

Never "fix" a stuck payment by manually changing status without
verifying provider state and ledger consequences.

------------------------------------------------------------------------

# 12. Testing Strategy

Testing must prove invariants and failure behavior, not just happy-path
endpoints.

## 12.1 Unit tests

Use JUnit 5, AssertJ, Mockito where appropriate: - Payment state
transition matrix. - Idempotency fingerprint logic. - Refund amount
calculations. - Risk rule evaluation. - Ledger balancing and account
rules. - Retry/backoff policy. - Provider response normalization.

Prefer testing pure domain logic without Spring context.

## 12.2 Integration tests

Use Testcontainers for PostgreSQL, Kafka, and Redis: - Outbox row
commits with aggregate update. - Relay publishes event and marks it. -
Crash-window duplicate publication is harmless. - Consumer inbox
prevents duplicate business effect. - DB rollback does not leave an
event published. - Schema migrations work from an empty DB and previous
version. - Kafka partition key preserves per-payment ordering.

## 12.3 Contract tests

-   Validate OpenAPI contracts.
-   Validate event payloads against schema.
-   Test backward/forward compatibility policy.
-   Use consumer-driven contract tests for synchronous service
    dependencies.
-   Fail CI when a breaking event/API change lacks a versioning plan.

## 12.4 End-to-end tests

Test scenarios: 1. Approved payment. 2. Declined payment. 3. Risk
review. 4. Duplicate create request with same idempotency key. 5. Same
key with changed body. 6. Kafka duplicate delivery. 7. Consumer crash
after DB commit before offset commit. 8. Provider processed request but
response timed out. 9. Provider unavailable then recovers. 10. Ledger
service unavailable. 11. Refund success and partial refund. 12. Refund
amount exceeds captured balance. 13. Webhook endpoint returns 500 then
recovers. 14. Reconciliation file contains duplicates and mismatches.
15. Merchant A cannot access Merchant B's payment.

## 12.5 Resilience / chaos tests

Inject: - Kafka broker unavailability. - Database connection
exhaustion. - Slow provider response. - Consumer process termination. -
Duplicate and delayed messages. - Malformed event. - Redis outage. - S3
access denied. - ECS task termination during processing.

Verify bounded failure, safe retries, no duplicate financial effects,
and successful recovery.

## 12.6 Performance tests

Use k6 or Gatling: - Payment create acceptance at 100 RPS baseline. -
Read API at 500 RPS. - Mixed workload. - Kafka consumer throughput and
lag recovery. - Hot merchant/payment key behavior. - Database connection
pool saturation. - Large reconciliation import.

Record: - Test environment and dataset. - Request mix and duration. -
p50/p95/p99. - Error rate. - CPU/memory. - DB connections/locks. - Kafka
lag. - Cost of test environment.

Do not claim performance numbers without a reproducible test report.

------------------------------------------------------------------------

# 13. CI/CD and Repository Engineering

## 13.1 Repository structure

A monorepo is recommended for the learning project because it simplifies
cross-service changes and contract testing. Keep services independently
buildable and deployable.

``` text
distributed-payment-platform/
├── services/
│   ├── merchant-service/
│   ├── payment-service/
│   ├── risk-service/
│   ├── processor-adapter-service/
│   ├── ledger-service/
│   ├── notification-service/
│   └── reconciliation-service/
├── contracts/
│   ├── openapi/
│   ├── events/
│   └── schemas/
├── platform/
│   ├── docker-compose/
│   ├── localstack/
│   └── scripts/
├── infra/
│   └── terraform/
│       ├── modules/
│       └── environments/
│           ├── dev/
│           └── staging/
├── tests/
│   ├── e2e/
│   ├── performance/
│   └── resilience/
├── docs/
│   ├── architecture/
│   ├── adr/
│   ├── runbooks/
│   └── threat-model/
└── README.md
```

## 13.2 Build standards

-   Java 21 toolchain.
-   Maven or Gradle; choose one and standardize.
-   Spring Boot 3.x on a supported patch release.
-   Spring dependency management/BOM.
-   Maven Enforcer or equivalent for Java/dependency constraints.
-   Spotless or Checkstyle for formatting.
-   SpotBugs and/or Error Prone where compatible.
-   JaCoCo for coverage; focus on critical domain logic rather than
    vanity percentages.
-   Flyway for schema migrations.
-   Testcontainers for integration tests.
-   Docker multi-stage builds and non-root runtime user.
-   Pin base image versions and scan images.
-   Generate SBOM (CycloneDX or SPDX).

## 13.3 Pull request pipeline

1.  Checkout and configure Java.
2.  Compile all affected services.
3.  Format and static analysis.
4.  Unit tests.
5.  Integration tests with Testcontainers.
6.  OpenAPI and event schema validation.
7.  Contract compatibility tests.
8.  Dependency vulnerability scan.
9.  Secret scan.
10. Build container image.
11. Container vulnerability scan.
12. Generate SBOM.
13. Publish immutable image to ECR on merge/tag.

## 13.4 Deployment pipeline

Use GitHub Actions with AWS OIDC federation: - No static AWS access keys
in GitHub secrets. - Build once and promote the same immutable image
digest. - Deploy to development automatically after merge. - Run smoke
and integration tests. - Require approval for staging/production-like
environment. - Use ECS rolling deployment or CodeDeploy blue/green. -
Configure deployment circuit breaker and rollback. - Run database
migrations as a controlled release step. - Keep backward-compatible
schema changes during rolling deployments.

### Expand/contract database migration

1.  Add nullable/new column or new table.
2.  Deploy code that can read old and new formats.
3.  Backfill data.
4.  Switch writes/reads.
5.  Verify.
6.  Remove old column in a later release.

Never deploy a destructive DB migration that breaks currently running
tasks during a rolling deployment.

------------------------------------------------------------------------

# 14. Implementation Roadmap

The roadmap is intentionally incremental. Do not build all services
simultaneously.

## Phase 0 --- Engineering foundation (3--5 days)

Deliverables: - Requirements and domain glossary. - C4 context/container
diagrams. - Payment/refund state machines. - Initial threat model. -
ADRs for service boundaries, Kafka, outbox, saga, DB ownership, and
deployment. - Monorepo, Java 21, Spring Boot baseline, formatting, CI.

Exit criteria: - All services can be built. - CI runs on a clean
checkout. - Local development instructions work.

## Phase 1 --- Vertical slice without Kafka (1 week)

Build: - Merchant registration/seed data. - Payment create/read APIs. -
PostgreSQL persistence. - Validation and error model. - Payment state
machine. - Idempotency key handling. - Flyway migrations. - Unit and
repository integration tests.

Exit criteria: - Same idempotency key and same request returns same
payment. - Same key with changed request returns conflict. - Merchant
isolation tests pass.

## Phase 2 --- Kafka and outbox (1--2 weeks)

Build: - Local Kafka environment. - Event envelope and schemas. - Outbox
table and relay. - Inbox deduplication. - Payment created event. -
Consumer retry and DLQ. - Correlation and trace propagation.

Exit criteria: - Crash-window duplicate event is safely handled. - DB
commit and event intent are atomic. - Consumer commits offset only after
durable processing.

## Phase 3 --- Risk and provider simulator (1--2 weeks)

Build: - Risk Service with versioned rules. - Risk request/result
events. - Provider adapter port. - Fake provider simulator. - Stable
provider idempotency reference. - Ambiguous timeout resolution. -
Payment saga persistence.

Exit criteria: - Approved, declined, review, transient failure, and
ambiguous timeout paths work. - Restarting Payment Service resumes saga
from durable state.

## Phase 4 --- Ledger (1--2 weeks)

Build: - Chart of accounts. - Journal transaction and lines. - Balanced
posting validation. - Unique source operation. - Immutable posting
rules. - Balance projection and rebuild. - Ledger events.

Exit criteria: - Duplicate ledger command creates no duplicate
journal. - Unbalanced journal is rejected. - Rebuild projection matches
journal-derived balances.

## Phase 5 --- Refunds and notifications (1--2 weeks)

Build: - Refund state machine and idempotency. - Partial refund limit
enforcement under concurrency. - Webhook signing and delivery. - Retry
with backoff and jitter. - Delivery audit and replay.

Exit criteria: - Concurrent refunds cannot exceed refundable amount. -
Webhook outages do not block payment processing. - Replay is authorized
and audited.

## Phase 6 --- Reconciliation (1 week)

Build: - S3 upload/import. - File checksum and duplicate detection. -
Row parser and validation. - Matching engine. - Exception queue and
report. - Safe reprocessing.

Exit criteria: - Re-importing the same file does not duplicate
records. - Every provider row is matched or assigned an explicit
exception category.

## Phase 7 --- AWS deployment (1--2 weeks)

Build: - Terraform VPC and subnet layout. - ECR, ECS, ALB, RDS, MSK, S3,
Redis. - IAM task roles, KMS, Secrets Manager. - CloudWatch logs,
metrics, alarms. - GitHub Actions OIDC deployment. - Health checks and
rollback.

Exit criteria: - A clean environment can be created from IaC. - Services
deploy without manual console configuration. - Smoke tests pass after
deployment. - Resources can be destroyed safely.

## Phase 8 --- Production readiness (1--2 weeks)

Build: - OpenTelemetry tracing. - Dashboards and alerts. - Load tests. -
Chaos/failure tests. - Backup/restore drill. - Runbooks and operational
playbooks. - Security review and dependency/image scans. - Architecture
documentation and demo script.

Exit criteria: - Critical failure scenarios are reproducible and recover
safely. - RPO/RTO assumptions are documented and tested. - No critical
ledger or idempotency invariant violations under test.

------------------------------------------------------------------------

# 15. Definition of Done

A feature is not complete because the happy path works.

For every service/use case: - Domain invariants are explicit and
tested. - API/event contracts are documented and versioned. - Database
migration is included. - Authorization and tenant isolation are
tested. - Logs, metrics, and traces are present. - Timeout and failure
behavior is defined. - Retry policy is bounded and safe. - Idempotency
behavior is defined. - Integration tests cover persistence and
messaging. - Runbook is updated for operationally significant
workflows. - Deployment is automated. - No secrets are committed. -
README instructions are reproducible.

------------------------------------------------------------------------

# 16. Architecture Decision Records to Write

Create one ADR per decision. Each ADR should state context, options,
decision, consequences, and revisit triggers.

1.  Monorepo vs polyrepo.
2.  ECS Fargate vs EKS.
3.  PostgreSQL database-per-service boundary.
4.  Kafka topic naming and partition keys.
5.  JSON Schema vs Avro/Protobuf.
6.  Polling outbox vs Debezium CDC.
7.  Saga orchestration vs choreography.
8.  Provider timeout and unknown-outcome handling.
9.  Ledger immutability and balance projection.
10. Redis usage and cache invalidation.
11. API credential authentication vs OAuth/OIDC.
12. Blue/green vs rolling ECS deployment.
13. Event retention and DLQ replay policy.
14. Multi-AZ and disaster recovery strategy.

------------------------------------------------------------------------

# 17. Interview and Learning Outcomes

Be prepared to explain these questions from your own implementation:

### Distributed systems

-   Why is exactly-once processing not an end-to-end guarantee?
-   What happens if the DB commits but Kafka publish fails?
-   What happens if Kafka publish succeeds but the relay crashes before
    marking the outbox row?
-   How does the inbox pattern prevent duplicate effects?
-   How do you recover a saga after a service restart?
-   Why is a provider timeout an unknown result rather than a failure?

### Kafka

-   How do partition keys affect ordering and parallelism?
-   What happens during consumer group rebalance?
-   When can an offset be committed safely?
-   How do you handle poison messages?
-   How do you evolve event schemas without breaking consumers?

### Databases

-   How do unique constraints protect idempotency under concurrency?
-   When would you use optimistic locking?
-   How do you prevent over-refunding under concurrent requests?
-   How do you rebuild a ledger balance projection?
-   What indexes support merchant-scoped cursor pagination?

### AWS and operations

-   Why use private subnets for tasks and databases?
-   How do ECS task roles differ from execution roles?
-   How do you rotate secrets?
-   How does deployment rollback work?
-   How do you test a backup?
-   How would you diagnose rising Kafka lag?

### Security

-   How do you prevent cross-merchant data access?
-   How do you protect webhook delivery against SSRF?
-   How are webhook signatures verified?
-   How do you prevent secrets from leaking into logs?
-   Why should the platform never store CVV?

------------------------------------------------------------------------

# 18. Demo Scenarios for the Final Project

The final demo should show failure handling, not just a successful
payment.

1.  Create a payment and show it progress asynchronously to captured.
2.  Submit the same request concurrently with the same idempotency key;
    show one payment.
3.  Reuse the key with a changed amount; show a conflict.
4.  Configure simulator to process a payment but drop the response; show
    `PROCESSING_UNKNOWN`, then status lookup resolves it without a
    duplicate charge.
5.  Stop a Kafka consumer; show lag rising, restart it, and show safe
    recovery.
6.  Publish a duplicate event; show inbox deduplication.
7.  Attempt an unbalanced ledger posting; show rejection.
8.  Attempt concurrent refunds exceeding the captured amount; show the
    invariant holds.
9.  Make a webhook endpoint return errors; show retries and eventual
    delivery.
10. Import a reconciliation file with a mismatch; show an exception
    record.
11. Kill a task during processing; show restart and workflow recovery.
12. Show a distributed trace spanning API, Kafka, processor adapter, and
    ledger.

------------------------------------------------------------------------

# 19. Suggested Build Order for the First 10 Working Days

  -----------------------------------------------------------------------
  Day                     Focus                   Concrete output
  ----------------------- ----------------------- -----------------------
  1                       Domain discovery        Glossary, actors,
                                                  functional requirements

  2                       State and invariants    Payment/refund state
                                                  diagrams and invariants

  3                       Architecture            C4 diagrams and service
                                                  ownership

  4                       Repository              Java 21, Spring Boot,
                                                  build, CI, formatting

  5                       Database                Payment schema and
                                                  Flyway migration

  6                       Domain model            Payment aggregate and
                                                  transition tests

  7                       API                     Create/retrieve
                                                  endpoints and error
                                                  contract

  8                       Idempotency             Unique-key handling and
                                                  concurrency tests

  9                       Local environment       PostgreSQL + Kafka +
                                                  Docker Compose

  10                      Outbox                  Atomic payment + outbox
                                                  persistence
  -----------------------------------------------------------------------

At the end of Day 10, you should have a working vertical slice and a
clear next milestone---not seven empty microservices.

------------------------------------------------------------------------

# 20. Final Engineering Principles

1.  Correctness before throughput.
2.  Database constraints before application-level assumptions.
3.  At-least-once delivery plus idempotent effects, not imaginary
    exactly-once guarantees.
4.  Durable workflow state, not in-memory orchestration.
5.  Immutable financial records with compensating entries.
6.  Explicit ownership of data and contracts.
7.  Timeouts and bounded retries on every remote boundary.
8.  Observability designed into the first service.
9.  Infrastructure as code and repeatable deployment.
10. Failure testing as a core feature.
11. Keep the first version small enough to finish.
12. Never claim production readiness merely because it runs on AWS.

**Recommended first milestone:** Build Payment Service + PostgreSQL +
idempotency + transactional outbox + one Kafka consumer. Prove the
correctness and crash-recovery behavior before adding more services.
