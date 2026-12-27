# Threat model (Phases 1 to 6)

Assets: payment records, merchant API keys, operator access, the audit log, the ledger, settlement files, webhook signing secrets. No card data is held.

Trust boundaries: internet to Payment and Notification Service, operators to Merchant Service, analysts to Risk,
Ledger and Reconciliation Service, service to service, service to database, services to Kafka, Processor Adapter to provider,
provider files to Reconciliation Service,
Notification Service to merchant servers.

| Threat | Control today | Still open |
|---|---|---|
| Stolen database reveals API keys | bcrypt hashes of 256-bit random secrets | |
| Merchant reads another's payment | Merchant scoping in SQL; the same 404 as for a missing payment | |
| Retried or raced request pays twice | Unique idempotency claim in the payment transaction | |
| Real card number is submitted | Only `tok_test_` tokens of letters and underscores pass | A number typed into `description` or `merchantReference` |
| Secrets or tokens leak into logs or responses | Redacted `toString`, no request echo, tokens never returned | Automated log scan |
| Forged log lines through headers | Strict correlation ID pattern | |
| Oversized or endless request bodies | 16 KiB limit, also enforced on chunked bodies | |
| Operator denies an action | Append-only audit row in the same transaction | The database owner could drop the trigger |
| API key guessing, or hash checks used to exhaust CPU | 256-bit secrets, format check, no hashing for unknown prefixes | Rate limiting |
| Revoked key keeps working | 30-second cache limit | |
| Internal endpoint called from outside | `SERVICE` role required | Network isolation in Phase 7 |
| Personal or payment data spreads through events | Events carry IDs, amount and currency. Only the risk and charge requests add the payment method token, which is a reference and not card data. | Topic ACLs in Phase 7 |
| A retry, crash or repeated message charges twice | One operation per payment, a provider idempotency key, and lookup before any resubmission | |
| Forged risk approval or provider result | The operation ID must match the payment's | Kafka authentication and ACLs in Phase 7 |
| Merchant probes the risk rules | Only `RISK_DECLINED` is shown | |
| Merchant outruns the velocity rules with a burst | Counted in the transaction that decides | |
| Someone alters the financial history | Triggers refuse changes, and unbalanced or extended journals. A regular check compares balances with journals. | The database owner could drop the triggers |
| Analyst posts a false adjustment | Append-only, with name, time and description | A second approval; one shared `finance-analyst` login until OIDC |
| Analyst denies or rewrites a decision | Append-only rows with name, time and note | One shared `risk-analyst` login until OIDC |
| Provider answer misread as "not executed" | Everything undocumented counts as unknown | |
| Malformed or hostile event stops a consumer | Schema check, then dead-letter; values are never copied to logs or headers | |
| Forged or replayed event | Inbox discards known event IDs | Kafka authentication and ACLs in Phase 7: anyone who can reach the broker can publish |
| Traffic interception | None locally | TLS in Phase 7 |
| Service starts with a missing password | It refuses to start and names the missing setting | |
| Operator password compromise | Random passwords, no defaults | OIDC with MFA |
| Webhook URL reaches internal systems (SSRF) | HTTPS on port 443 only. The address is checked when connecting. No redirects or proxy, and the answer is never shown. | Outbound network rules in Phase 7 |
| Webhooks directed at someone else's server | Nothing is sent before the endpoint answers a challenge, at most one every 10 seconds | |
| Forged or recorded webhook deceives a merchant | HMAC signature over ID, time and body | The merchant must check signature and age |
| Stolen database reveals signing secrets | AES-256-GCM, with the key outside the database | The key cannot be rotated yet |
| Slow or endless answers exhaust the sender | 10 seconds for a whole attempt, a size limit, and 2 requests per endpoint | |
| Refunds exceed the payment, or repeat | Payment row lock, a check constraint, and an idempotency key at every step | |
| Stolen API key refunds payments | Refunds only return money to the original payment. Each records the key that asked. | Scopes per key; an alert on unusual refunds |
| Unauthorized or denied webhook replay | Own deliveries only, with an append-only audit row that names the key | |
| Forged settlement file turns unpaid payments into paid ones | Files alone change nothing: an analyst has to confirm each outcome, and only unknown ones can change | Files are not signed. Write access to the bucket in Phase 7 |
| Incomplete file makes real payments look unpaid | Row count at the end, whole periods only, and no conclusion while rows are unexplained | |
| Hostile file content | Size limit, strict characters and lengths. Invalid content is not stored, logged or shown. | |
| Analyst resolves or closes a difference wrongly, or denies it | Only outcomes that the files show. Append-only decisions with name, time and note. | A second approval; one shared `finance-analyst` login until OIDC |
| Card data arrives in a settlement file | The format has no field for it | A number placed in a reference |
