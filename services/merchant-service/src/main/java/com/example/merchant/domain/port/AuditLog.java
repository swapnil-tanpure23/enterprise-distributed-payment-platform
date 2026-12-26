package com.example.merchant.domain.port;

import java.util.Map;
import java.util.UUID;

/** Append-only record of privileged actions, written in the same transaction as the change. */
public interface AuditLog {

  void record(
      String actor, String action, String targetType, UUID targetId, Map<String, Object> detail);
}
