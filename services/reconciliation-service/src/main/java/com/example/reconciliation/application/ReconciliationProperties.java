package com.example.reconciliation.application;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param provider whose files are accepted
 * @param clockTolerance how far the provider's clock and ours may differ
 */
@Validated
@ConfigurationProperties("app.reconciliation")
public record ReconciliationProperties(
    @NotNull Path filesDirectory,
    @NotBlank String provider,
    @NotNull Duration pollInterval,
    @Min(1) long maxFileBytes,
    @NotNull Duration clockTolerance) {}
