package com.example.notification.domain.model;

import java.time.Duration;
import java.time.Instant;

/** One request to an endpoint. Without an HTTP status there was no answer. */
public record Attempt(
    int number, Instant attemptedAt, Duration duration, Integer httpStatus, String errorCode) {}
