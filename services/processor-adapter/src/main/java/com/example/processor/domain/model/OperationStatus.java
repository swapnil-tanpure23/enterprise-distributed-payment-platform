package com.example.processor.domain.model;

public enum OperationStatus {
  /** Certainly not executed yet. */
  REQUESTED,
  /** Being submitted for the first time. */
  IN_FLIGHT,
  /** May have been executed. */
  UNKNOWN,
  /** A charge that succeeded. */
  CAPTURED,
  /** A refund that succeeded. */
  REFUNDED,
  DECLINED,
  /** Certainly not executed, and given up. */
  FAILED,
  /** May have been executed, and finding out was given up. */
  UNRESOLVED
}
