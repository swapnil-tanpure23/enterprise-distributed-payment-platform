package com.example.payment.domain.model;

import java.time.Instant;

/** One step in a payment's history. {@code from} is null for the first. */
public record StateTransition(
    int sequence, PaymentStatus from, PaymentStatus to, String reasonCode, Instant occurredAt) {}
