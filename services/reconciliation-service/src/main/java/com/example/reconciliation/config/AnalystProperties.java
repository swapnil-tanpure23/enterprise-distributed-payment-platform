package com.example.reconciliation.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Seeded analyst. Interim until an OIDC provider is introduced; see ADR 0011. */
@Validated
@ConfigurationProperties("app.finance-analyst")
public record AnalystProperties(
    @NotBlank String username, @NotBlank @Size(min = 16) String password) {

  @Override
  public String toString() {
    return "AnalystProperties[" + username + "]";
  }
}
