# 0022. Notification Service owns webhooks

**Status:** Accepted

## Context

Merchant servers are slow, fail for hours and must never hold up payments. The blueprint puts the endpoints in the Merchant Service database.

## Decision

A separate service consumes status events and owns endpoints, deliveries and attempts. Its queue is a database table, not a Kafka topic, because each delivery waits for its own time and one dead endpoint must not block others. Delivery is at least once and unordered. Merchants manage endpoints and replays with their API keys, and an endpoint must answer a challenge before it receives anything.

## Consequences

Sending needs no call to Merchant Service. Queued webhooks of a merchant suspended later are still sent. Receivers must ignore repeated IDs.

## Revisit when

The queue table limits throughput, or merchants need to choose event types per endpoint.
