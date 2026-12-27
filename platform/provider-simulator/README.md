# Provider simulator

Behaves like an external payment provider over HTTP, including the ways a real one goes wrong. It
moves no money and accepts test tokens only.

## API

| Request | Answer |
|---|---|
| `POST /v1/charges` with `Idempotency-Key` and `{amountMinor, currency, paymentMethodToken}` | `200` with `{reference, status, code}`, where `status` is `CAPTURED` or `DECLINED` |
| `GET /v1/charges/{idempotencyKey}` | The same body, or `404` if the key was never executed |
| `POST /v1/refunds` with `Idempotency-Key` and `{amountMinor, currency, chargeReference}` | The same, where `status` is `REFUNDED` or `DECLINED` |
| `GET /v1/refunds/{idempotencyKey}` | The same body, or `404` if the key was never executed |
| `GET /v1/settlements?from=...&to=...` | A settlement file for a past period, with ISO 8601 times in UTC. The end is exclusive. |
| `GET /v1/stats` | How many charges and refunds were executed |

What it promises, and the Processor Adapter relies on:

- A key is executed at most once, for good. Repeating it returns the original result.
- `503` means the operation was not executed and may be tried again.
- `409` means the key was already used for a different operation.
- Refunds never exceed their charge. One that would is declined with `EXCEEDS_CHARGE`.
- A settlement file lists every charge and refund that moved money in its period, and no declined ones.
- Anything else, including silence, promises nothing.

## Settlement file

```
settlement,1,simulator,2026-12-27T00:00:00Z,2026-12-28T00:00:00Z
row_reference,provider_reference,operation_id,status,amount_minor,currency,occurred_at
stl_123,sim_123,c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80,CAPTURED,12550,INR,2026-12-27T10:15:30Z
end,1
```

`operation_id` is the idempotency key. `status` is `CAPTURED` or `REFUNDED`, and the amount is always
positive. Fields contain no commas or quotes. The last line counts the rows, which shows that the file
is complete.

## Test tokens

| Token | Behaviour |
|---|---|
| `tok_test_visa_approved` | Captured |
| `tok_test_visa_declined` | Declined with `INSUFFICIENT_FUNDS` |
| `tok_test_transient_error` | `503` twice, then captured |
| `tok_test_provider_unavailable` | Always `503` |
| `tok_test_response_lost` | Captured, but the answer never arrives. Looking it up works. |
| `tok_test_request_lost` | The first request vanishes without being executed. Later ones are captured. |
| `tok_test_unresolvable` | Captured, but neither the answer nor any lookup works |
| Any other | Declined with `UNKNOWN_TOKEN` |

`tok_test_blocked` never gets here: a risk rule declines it.

These are charged normally and act up when the charge is refunded:

| Token | Behaviour of a refund |
|---|---|
| `tok_test_refund_declined` | Declined with `REFUND_REFUSED` |
| `tok_test_refund_transient_error` | `503` twice, then refunded |
| `tok_test_refund_provider_unavailable` | Always `503` |
| `tok_test_refund_response_lost` | Refunded, but the answer never arrives. Looking it up works. |
| `tok_test_refund_request_lost` | The first request vanishes without being executed. Later ones are refunded. |
| `tok_test_refund_unresolvable` | Refunded, but neither the answer nor any lookup works |
