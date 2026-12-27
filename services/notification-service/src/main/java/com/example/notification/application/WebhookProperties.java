package com.example.notification.application;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param secretsKey 32 bytes in base64 that encrypt all signing secrets
 * @param allowInsecureTargets permits http and private addresses; never in production
 * @param verificationInterval shortest time between two verifications of one endpoint
 * @param secretOverlap how long the old secret still signs after a rotation
 * @param concurrency most webhooks sent at once
 * @param timeout for a whole attempt, however slowly the answer drips in
 * @param lease how long a worker may hold a delivery; longer than the timeout
 * @param maxAttempts before a delivery fails, counted again after a replay
 */
@Validated
@ConfigurationProperties("app.webhooks")
public record WebhookProperties(
    @NotBlank String secretsKey,
    boolean allowInsecureTargets,
    @Min(1) int maxEndpointsPerMerchant,
    @NotNull Duration verificationInterval,
    @NotNull Duration secretOverlap,
    @NotNull Duration pollInterval,
    @Min(1) int concurrency,
    @Min(1) int concurrencyPerEndpoint,
    @NotNull Duration connectTimeout,
    @NotNull Duration timeout,
    @NotNull Duration lease,
    @Min(1) int maxAttempts,
    @NotNull Duration initialBackoff,
    @NotNull Duration maxBackoff) {

  /** Leaves out the key, which must not reach logs. */
  @Override
  public String toString() {
    return "WebhookProperties[...]";
  }
}
