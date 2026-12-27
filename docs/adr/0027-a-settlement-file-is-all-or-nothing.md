# 0027. A settlement file is all or nothing

**Status:** Accepted

## Context

We also draw conclusions from what a file does not contain, so a cut-off file is dangerous. One bad row should not hold up thousands of good ones.

## Decision

Reject the whole file if its header, period, encoding or row count is wrong. Keep a single malformed row as `INVALID_ROW` and import the rest. Import in one transaction and recognise repeats by checksum. Reach files through a port, with a directory now and S3 in Phase 7.

## Consequences

A file is either fully compared or not stored at all. A file is held in memory, so its size is limited.

## Revisit when

Files grow beyond 20 MB.
