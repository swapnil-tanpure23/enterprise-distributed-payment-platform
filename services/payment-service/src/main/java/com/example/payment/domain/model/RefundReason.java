package com.example.payment.domain.model;

/** Why the merchant gives money back. */
public enum RefundReason {
  CUSTOMER_REQUEST,
  DUPLICATE_PAYMENT,
  FRAUD,
  OTHER
}
