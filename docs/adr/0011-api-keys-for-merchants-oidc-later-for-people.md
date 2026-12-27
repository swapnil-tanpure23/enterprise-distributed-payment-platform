# 0011. API keys for merchants, OIDC later for people

**Status:** Accepted, operator part is interim

## Context

Merchant servers and human operators authenticate differently. No blueprint phase includes an identity provider.

## Decision

Merchants send `Authorization: ApiKey <prefix>.<secret>`. Payment and Notification Service have Merchant Service verify it and refuse requests when it cannot. Operators, risk and finance analysts, and services use HTTP Basic with seeded identities whose passwords come only from the environment.

## Consequences

Merchant authentication is complete. Operators have no MFA, sessions or self-service, so merchant user roles are not available yet.

## Revisit when

The identity provider decision in [open questions](../open-questions.md).
