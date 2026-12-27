package com.example.notification.domain.port;

import com.example.notification.domain.model.Attempt;
import com.example.notification.domain.model.Delivery;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The durable delivery queue and its history. */
public interface Deliveries {

  record NewDelivery(
      UUID id,
      UUID endpointId,
      UUID merchantId,
      UUID eventId,
      String eventType,
      String payload,
      String correlationId,
      String traceparent,
      Instant createdAt) {}

  /**
   * A delivery held by one worker.
   *
   * @param number of this attempt, over the whole life of the delivery
   * @param roundAttempt number of this attempt since the last replay
   * @param version identifies this claim
   */
  record Claimed(
      UUID id,
      UUID endpointId,
      UUID eventId,
      String url,
      Endpoints.Secrets secrets,
      String payload,
      int number,
      int roundAttempt,
      long version,
      String correlationId,
      String traceparent) {}

  /** Every field may be null, which means any. {@code before} is the last one already seen. */
  record Filter(UUID endpointId, Delivery.Status status, UUID before) {}

  /** Does nothing if this event already has a delivery to this endpoint. */
  void insert(NewDelivery delivery);

  /**
   * Takes due deliveries, but only a few of the same endpoint at once. Endpoints that are slow or
   * down therefore cannot use up all workers.
   */
  List<Claimed> claim(int limit, int perEndpoint, Duration lease);

  void recordAttempt(UUID deliveryId, Attempt attempt);

  /** These return false, changing nothing, if the claim is no longer valid. */
  boolean delivered(Claimed claim, Attempt attempt);

  boolean retryLater(Claimed claim, Attempt attempt, Duration delay);

  boolean failed(Claimed claim, Attempt attempt);

  void cancelPending(UUID endpointId, Instant now);

  Optional<Delivery> find(UUID merchantId, UUID id);

  /** Newest first. */
  List<Delivery> search(UUID merchantId, Filter filter, int limit);

  List<Attempt> attempts(UUID deliveryId);

  /** Queues a finished delivery again. Returns false if it is still pending. */
  boolean replay(UUID id, Instant now);
}
