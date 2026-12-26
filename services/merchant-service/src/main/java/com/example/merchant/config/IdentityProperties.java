package com.example.merchant.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Seeded operator and service identities. Interim until an OIDC provider is introduced; see ADR
 * 0011.
 */
@Validated
@ConfigurationProperties("app")
public record IdentityProperties(@NotEmpty @Valid List<Identity> identities) {

  public enum Role {
    PLATFORM_ADMIN,
    OPS_ANALYST,
    SERVICE
  }

  public record Identity(
      @NotBlank String username, @NotBlank @Size(min = 16) String password, @NotNull Role role) {

    @Override
    public String toString() {
      return "Identity[" + username + ", " + role + "]";
    }
  }
}
