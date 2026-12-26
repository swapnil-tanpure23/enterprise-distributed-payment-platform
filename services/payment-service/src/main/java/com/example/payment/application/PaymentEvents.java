package com.example.payment.application;

import com.example.payment.domain.model.Payment;

/** Announces payment changes to other services as part of the current transaction. */
public interface PaymentEvents {

  void created(Payment payment);
}
