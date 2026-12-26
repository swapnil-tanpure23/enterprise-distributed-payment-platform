# 0018. Spring Boot 3.5

**Status:** Accepted, please confirm

## Context

The blueprint asks for Spring Boot 3.x on a supported release. Open-source support for 3.5, the last 3.x line, ended on 2026-06-30.

## Decision

Use 3.5.16, the newest 3.x release, as the blueprint names 3.x explicitly.

## Consequences

No free security fixes from here on. Upgrading is cheapest while there are only two services.

## Revisit when

Before anything is exposed to the internet, at the latest.
