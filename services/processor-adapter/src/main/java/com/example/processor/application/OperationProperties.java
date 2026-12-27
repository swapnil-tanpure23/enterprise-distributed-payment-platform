package com.example.processor.application;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param concurrency most provider calls at once
 * @param lease how long a worker may hold an operation; longer than a lookup and a submission take
 * @param maxSubmissions tries before an operation that never happened is given up
 * @param maxLookups tries before an unknown outcome is handed to a person
 */
@Validated
@ConfigurationProperties("app.operations")
public record OperationProperties(
    @NotNull Duration pollInterval,
    @Min(1) int concurrency,
    @NotNull Duration lease,
    @Min(1) int maxSubmissions,
    @Min(1) int maxLookups,
    @NotNull Duration initialBackoff,
    @NotNull Duration maxBackoff) {}
