# 0024. Webhook targets must be public

**Status:** Accepted

## Context

Merchants choose the URLs we call. Without limits they could reach internal systems through us.

## Decision

Accept only `https` URLs on port 443 with a host name. Resolve the host in the HTTP client itself, refuse it if any address is not public, and connect only to the checked addresses. Follow no redirects, use no proxy, and never show merchants the answer's body. A setting lifts the URL and address rules for local development. It is off by default.

## Consequences

A DNS answer that changes between check and connection gains nothing. Merchants cannot use private networks or IP addresses.

## Revisit when

Phase 7 adds an outbound proxy or network rules as a second barrier.
