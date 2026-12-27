package com.example.platform.merchant;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.merchant-directory")
public record MerchantDirectoryProperties(
    @NotBlank String baseUrl,
    @NotBlank String username,
    @NotBlank String password,
    @NotNull Duration connectTimeout,
    @NotNull Duration readTimeout,
    @NotNull Duration cacheTtl) {

  @Override
  public String toString() {
    return "MerchantDirectoryProperties[" + baseUrl + "]";
  }
}
