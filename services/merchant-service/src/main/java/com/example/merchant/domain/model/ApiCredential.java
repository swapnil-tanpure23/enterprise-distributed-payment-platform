package com.example.merchant.domain.model;

import com.example.merchant.domain.exception.MerchantException;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** A merchant API key as stored: the public prefix and a one-way hash, never the secret. */
public record ApiCredential(
    UUID id,
    UUID merchantId,
    String prefix,
    String secretHash,
    Instant createdAt,
    Instant expiresAt,
    Instant revokedAt) {

  public static ApiCredential issue(
      UUID id, UUID merchantId, String prefix, String secretHash, Instant now) {
    return new ApiCredential(id, merchantId, prefix, secretHash, now, null, null);
  }

  public boolean isUsableAt(Instant now) {
    return revokedAt == null && (expiresAt == null || now.isBefore(expiresAt));
  }

  /** Revoking twice is harmless and keeps the original revocation time. */
  public ApiCredential revoke(Instant now) {
    return revokedAt != null
        ? this
        : new ApiCredential(id, merchantId, prefix, secretHash, createdAt, expiresAt, now);
  }

  /** Retires this credential after a rotation, leaving it usable for the grace period. */
  public ApiCredential supersede(Instant now, Duration gracePeriod) {
    if (!isUsableAt(now)) {
      throw new MerchantException(
          MerchantException.Reason.CREDENTIAL_NOT_ACTIVE,
          "Only an active credential can be rotated.");
    }
    if (gracePeriod.isZero()) {
      return revoke(now);
    }
    Instant graceEnd = now.plus(gracePeriod);
    Instant end = expiresAt != null && expiresAt.isBefore(graceEnd) ? expiresAt : graceEnd;
    return new ApiCredential(id, merchantId, prefix, secretHash, createdAt, end, null);
  }
}
