package com.example.notification.domain.port;

import com.example.notification.domain.model.Endpoint;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Durable endpoints. Secrets go in and out encrypted. */
public interface Endpoints {

  /** What is needed to sign for an endpoint. {@code previous} is null once it has expired. */
  record Secrets(byte[] current, byte[] previous) {}

  /** Makes this merchant's other requests to add an endpoint wait for this transaction. */
  void lockMerchant(UUID merchantId);

  int count(UUID merchantId);

  /** Returns false if the merchant already uses this URL. */
  boolean insert(Endpoint endpoint, byte[] secret);

  /** Neither these nor the next two find deleted endpoints. */
  List<Endpoint> list(UUID merchantId);

  Optional<Endpoint> find(UUID merchantId, UUID id);

  Optional<Endpoint> findForUpdate(UUID merchantId, UUID id);

  /** Active endpoints of a merchant. They cannot be deleted before this transaction ends. */
  List<UUID> activeForShare(UUID merchantId);

  Secrets secrets(UUID id, Instant now);

  /** Returns false if the last verification is less than the interval ago. */
  boolean startVerification(UUID id, Instant now, Duration interval);

  void activate(UUID id, Instant now);

  /** The current secret becomes the previous one, and replaces any that was there. */
  void rotateSecret(UUID id, byte[] secret, Instant previousExpiresAt, Instant now);

  void delete(UUID id, Instant now);
}
