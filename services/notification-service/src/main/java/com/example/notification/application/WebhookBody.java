package com.example.notification.application;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.Map;

/** What merchants receive. {@code timestamp} says when it happened, not when it was sent. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record WebhookBody(String type, Instant timestamp, Map<String, Object> data) {}
