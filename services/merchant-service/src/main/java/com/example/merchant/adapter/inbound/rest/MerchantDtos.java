package com.example.merchant.adapter.inbound.rest;

import com.example.merchant.application.CredentialService.IssuedCredential;
import com.example.merchant.domain.model.ApiCredential;
import com.example.merchant.domain.model.Merchant;
import com.example.merchant.domain.model.MerchantStatus;
import com.example.platform.kernel.CurrencyCode;
import com.example.platform.kernel.PublicId;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response bodies, kept separate from the domain so either can change alone. */
final class MerchantDtos {

  private MerchantDtos() {}

  record RegisterRequest(
      @NotBlank @Pattern(regexp = "[A-Za-z0-9._-]{1,120}") String externalReference,
      @NotBlank @Size(max = 200) String legalName,
      @NotBlank @Size(max = 160) String displayName,
      @NotNull CurrencyCode defaultCurrency,
      @NotNull Long perTransactionLimitMinor,
      @NotNull Long dailyLimitMinor) {}

  record StatusRequest(@NotNull MerchantStatus status) {}

  record LimitsRequest(@NotNull Long perTransactionLimitMinor, @NotNull Long dailyLimitMinor) {}

  record RotateRequest(@NotNull @PositiveOrZero @Max(604_800) Integer gracePeriodSeconds) {}

  record MerchantResponse(
      String merchantId,
      String externalReference,
      String legalName,
      String displayName,
      MerchantStatus status,
      CurrencyCode defaultCurrency,
      long perTransactionLimitMinor,
      long dailyLimitMinor,
      Instant createdAt,
      Instant updatedAt) {

    static MerchantResponse from(Merchant m) {
      return new MerchantResponse(
          PublicId.MERCHANT.encode(m.id()),
          m.externalReference(),
          m.legalName(),
          m.displayName(),
          m.status(),
          m.currency(),
          m.limits().perTransactionMinor(),
          m.limits().dailyMinor(),
          m.createdAt(),
          m.updatedAt());
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record CredentialResponse(
      String credentialId, String prefix, Instant createdAt, Instant expiresAt, Instant revokedAt) {

    static CredentialResponse from(ApiCredential c) {
      return new CredentialResponse(
          PublicId.CREDENTIAL.encode(c.id()),
          c.prefix(),
          c.createdAt(),
          c.expiresAt(),
          c.revokedAt());
    }
  }

  record CredentialList(List<CredentialResponse> items) {}

  record IssuedCredentialResponse(String credentialId, String apiKey, Instant createdAt) {

    static IssuedCredentialResponse from(IssuedCredential issued) {
      return new IssuedCredentialResponse(
          PublicId.CREDENTIAL.encode(issued.credential().id()),
          issued.apiKey(),
          issued.credential().createdAt());
    }

    @Override
    public String toString() {
      return "IssuedCredentialResponse[" + credentialId + ", apiKey=<redacted>]";
    }
  }

  record VerifyRequest(@NotBlank @Size(max = 200) String apiKey) {

    @Override
    public String toString() {
      return "VerifyRequest[apiKey=<redacted>]";
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record VerifyResponse(boolean valid, VerifiedMerchant merchant) {}

  record VerifiedMerchant(
      UUID id,
      MerchantStatus status,
      CurrencyCode currency,
      long perTransactionLimitMinor,
      long dailyLimitMinor) {

    static VerifiedMerchant from(Merchant m) {
      return new VerifiedMerchant(
          m.id(),
          m.status(),
          m.currency(),
          m.limits().perTransactionMinor(),
          m.limits().dailyMinor());
    }
  }
}
