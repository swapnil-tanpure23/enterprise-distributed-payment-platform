# 0001. Monorepo

**Status:** Accepted

## Context

One developer changes services and contracts together.

## Decision

Keep one Maven multi-module repository. Each service still builds alone with `-pl <service> -am`.

## Consequences

Cross-service changes land in one commit. CI builds everything until that becomes slow.

## Revisit when

Separate teams, or CI above ten minutes.
