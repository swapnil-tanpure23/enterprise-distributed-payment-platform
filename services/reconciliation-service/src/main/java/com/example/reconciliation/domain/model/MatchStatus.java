package com.example.reconciliation.domain.model;

/** Every row of a settlement file ends with exactly one of these. */
public enum MatchStatus {
  MATCHED,
  /** An earlier file already had the identical row. Files may overlap. */
  REPEATED,
  /** We know of no such operation. */
  MISSING_INTERNAL,
  AMOUNT_MISMATCH,
  /** We believe the operation ended differently. */
  STATUS_MISMATCH,
  /** The provider's reference and the operation ID do not belong together. */
  REFERENCE_MISMATCH,
  /** The provider says it happened at a time at which it cannot have. */
  DATE_MISMATCH,
  /** The row answers what we could not find out. */
  UNRESOLVED,
  /** The provider lists the same transaction again, or reuses a row's name. */
  DUPLICATE_PROVIDER_ROW,
  /** The row does not follow the file format. */
  INVALID_ROW,
  /** The only one without a row: files cover an operation of ours, and none lists it. */
  MISSING_PROVIDER;

  public boolean isException() {
    return this != MATCHED && this != REPEATED;
  }
}
