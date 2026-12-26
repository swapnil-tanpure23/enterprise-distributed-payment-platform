package com.example.platform.messaging;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param pollInterval pause between looks at an empty outbox
 * @param ackTimeout longest wait for one broker acknowledgement
 * @param lease how long a relay may hold events before another relay takes over
 */
@Validated
@ConfigurationProperties("app.outbox")
public record OutboxProperties(
    @NotNull Duration pollInterval,
    @DefaultValue("100") @Min(1) int batchSize,
    @DefaultValue("15s") @NotNull Duration ackTimeout,
    @DefaultValue("60s") @NotNull Duration lease) {

  @AssertTrue(message = "lease must be at least twice the acknowledgement timeout")
  boolean isLeaseLongEnough() {
    return lease.compareTo(ackTimeout.multipliedBy(2)) >= 0;
  }
}
