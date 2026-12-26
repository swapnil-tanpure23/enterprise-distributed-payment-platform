package com.example.risk.domain.port;

import com.example.risk.domain.model.AcceptedPayment;

/** Durable payment counts and amounts per merchant and minute. */
public interface VelocityBuckets {

  /** Not idempotent: each call counts the payment again. */
  void add(AcceptedPayment payment);
}
