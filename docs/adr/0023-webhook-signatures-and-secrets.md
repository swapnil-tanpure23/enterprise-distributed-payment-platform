# 0023. Webhook signatures and secrets

**Status:** Accepted

## Context

Receivers must recognise genuine webhooks. We must be able to sign, so a hash of the secret is not enough. The blueprint asks for Secrets Manager.

## Decision

Sign the ID, time and body with HMAC-SHA256 as the Standard Webhooks specification describes. Give each endpoint its own secret, shown once. Store it encrypted with AES-256-GCM, bound to its endpoint, under a key that comes from the environment. After a rotation, sign with both secrets for 24 hours.

## Consequences

Merchants can use existing libraries. A stolen database alone reveals no secret. In Phase 7 only one key belongs in Secrets Manager, not one entry per endpoint. That key cannot be rotated yet.

## Revisit when

The encryption key has to be rotated, or a key management service becomes available in Phase 7.
