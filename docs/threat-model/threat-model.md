# Threat model (Phases 1 and 2)

Assets: payment records, merchant API keys, operator access, the audit log. No card data is held.

Trust boundaries: internet to Payment Service, operators to Merchant Service, service to service,
service to database, services to Kafka.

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
| Personal or payment data spreads through events | Events carry IDs, amount and currency only | |
| Malformed or hostile event stops a consumer | Schema check, then dead-letter; values are never copied to logs or headers | |
| Forged or replayed event | Inbox discards known event IDs | Kafka authentication and ACLs in Phase 7: anyone who can reach the broker can publish |
| Traffic interception | None locally | TLS in Phase 7 |
| Operator password compromise | Random passwords, no defaults | OIDC with MFA |
| Webhook SSRF | Not applicable yet | Phase 5 |
