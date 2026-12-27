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
| `GET /v1/stats` | How many charges and refunds were executed |

What it promises, and the Processor Adapter relies on:

- A key is executed at most once, for good. Repeating it returns the original result.
- `503` means the operation was not executed and may be tried again.
- `409` means the key was already used for a different operation.
- Refunds never exceed their charge. One that would is declined with `EXCEEDS_CHARGE`.
- Anything else, including silence, promises nothing.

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
