# Runbooks

## Payment Service returns 503 `DEPENDENCY_UNAVAILABLE`

- **Impact:** merchants whose key is not cached cannot create or read payments. Stored data is safe.
- **Check:** Merchant Service readiness at `:9081/actuator/health/readiness`, then the
  `Cannot authenticate request` warnings in the Payment Service log, which carry the cause.
- **If the cause is 401:** the two services were given different `PAYMENT_SERVICE_PASSWORD` values.
- **Recover:** restore Merchant Service. Payment Service needs no restart.
- **Afterwards:** merchants can safely retry with the same idempotency keys.

## `CONCURRENT_MODIFICATION` appears

Row locks should make this impossible. Treat it as a bug: find the correlation ID in the logs and
compare it with `payment_state_transitions`. Do not edit the payment row by hand.
