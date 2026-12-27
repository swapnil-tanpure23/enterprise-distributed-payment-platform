package com.example.notification.domain.port;

import java.util.Map;
import java.util.UUID;

/** Append-only record of who changed what, written in the same transaction as the change. */
public interface AuditLog {

  void record(
      String actor, String action, String targetType, UUID targetId, Map<String, Object> detail);
}
