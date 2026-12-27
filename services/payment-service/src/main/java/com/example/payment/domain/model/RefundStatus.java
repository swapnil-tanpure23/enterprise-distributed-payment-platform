package com.example.payment.domain.model;

public enum RefundStatus {
  /** Requested, and the money set aside. The provider may already have been asked. */
  PENDING_PROCESSOR,
  /** The provider gave no answer. The refund may have happened. */
  PROCESSING_UNKNOWN,
  SUCCEEDED,
  DECLINED,
  /** Whether it happened could not be found out, and a person must. */
  FAILED_REQUIRES_REVIEW;

  public boolean canBecome(RefundStatus next) {
    boolean settled = next == SUCCEEDED || next == DECLINED;
    return switch (this) {
      case PENDING_PROCESSOR -> next != PENDING_PROCESSOR;
      case PROCESSING_UNKNOWN -> settled || next == FAILED_REQUIRES_REVIEW;
      case FAILED_REQUIRES_REVIEW -> settled;
      case SUCCEEDED, DECLINED -> false;
    };
  }
}
