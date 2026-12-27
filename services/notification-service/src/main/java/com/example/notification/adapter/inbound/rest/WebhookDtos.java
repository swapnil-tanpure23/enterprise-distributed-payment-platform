package com.example.notification.adapter.inbound.rest;

import com.example.notification.application.DeliveryService;
import com.example.notification.application.EndpointService;
import com.example.notification.domain.model.Attempt;
import com.example.notification.domain.model.Delivery;
import com.example.notification.domain.model.Endpoint;
import com.example.notification.domain.policy.WebhookUrl;
import com.example.platform.kernel.PublicId;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;

/** Request and response bodies. */
final class WebhookDtos {

  private WebhookDtos() {}

  record CreateEndpointRequest(@NotBlank @Size(max = WebhookUrl.MAX_LENGTH) String url) {}

  /** {@code secret} is only present right after it was created. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record EndpointResponse(
      String endpointId,
      String url,
      Endpoint.Status status,
      String secret,
      Instant previousSecretExpiresAt,
      Instant createdAt,
      Instant updatedAt) {

    static EndpointResponse from(Endpoint endpoint) {
      return from(endpoint, null);
    }

    static EndpointResponse from(EndpointService.WithSecret created) {
      return from(created.endpoint(), created.secret());
    }

    private static EndpointResponse from(Endpoint e, String secret) {
      return new EndpointResponse(
          PublicId.WEBHOOK_ENDPOINT.encode(e.id()),
          e.url(),
          e.status(),
          secret,
          e.previousSecretExpiresAt(),
          e.createdAt(),
          e.updatedAt());
    }

    /** Leaves out the secret, which must not reach logs. */
    @Override
    public String toString() {
      return "EndpointResponse[" + endpointId + "]";
    }
  }

  record EndpointList(List<EndpointResponse> items) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record DeliveryResponse(
      String deliveryId,
      String endpointId,
      String eventId,
      String eventType,
      Delivery.Status status,
      int attemptCount,
      Instant nextAttemptAt,
      Integer lastHttpStatus,
      String lastErrorCode,
      Instant createdAt,
      Instant deliveredAt,
      List<AttemptResponse> attempts) {

    static DeliveryResponse from(Delivery delivery) {
      return from(delivery, null);
    }

    static DeliveryResponse from(DeliveryService.Details details) {
      return from(
          details.delivery(), details.attempts().stream().map(AttemptResponse::from).toList());
    }

    private static DeliveryResponse from(Delivery d, List<AttemptResponse> attempts) {
      return new DeliveryResponse(
          PublicId.WEBHOOK_DELIVERY.encode(d.id()),
          PublicId.WEBHOOK_ENDPOINT.encode(d.endpointId()),
          PublicId.EVENT.encode(d.eventId()),
          d.eventType(),
          d.status(),
          d.attempts(),
          d.nextAttemptAt(),
          d.lastHttpStatus(),
          d.lastErrorCode(),
          d.createdAt(),
          d.deliveredAt(),
          attempts);
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record AttemptResponse(
      int number, Instant attemptedAt, long durationMs, Integer httpStatus, String errorCode) {

    static AttemptResponse from(Attempt a) {
      return new AttemptResponse(
          a.number(), a.attemptedAt(), a.duration().toMillis(), a.httpStatus(), a.errorCode());
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record DeliveryPage(List<DeliveryResponse> items, String nextCursor) {}
}
