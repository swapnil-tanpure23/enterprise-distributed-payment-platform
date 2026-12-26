package com.example.platform.messaging;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * @param maxRetries retries before an unexpected failure is dead-lettered
 */
@Validated
@ConfigurationProperties("app.consumer.retry")
public record ConsumerRetryProperties(
    @DefaultValue("1s") @NotNull Duration initialInterval,
    @DefaultValue("30s") @NotNull Duration maxInterval,
    @DefaultValue("5") @Min(0) int maxRetries) {}
