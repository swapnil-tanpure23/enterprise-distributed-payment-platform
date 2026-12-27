package com.example.notification.adapter.inbound.rest;

import com.example.notification.adapter.inbound.rest.WebhookDtos.DeliveryPage;
import com.example.notification.adapter.inbound.rest.WebhookDtos.DeliveryResponse;
import com.example.notification.application.DeliveryService;
import com.example.notification.domain.model.Delivery;
import com.example.notification.domain.port.Deliveries.Filter;
import com.example.platform.kernel.PublicId;
import com.example.platform.merchant.MerchantProfile;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/webhook-deliveries")
class DeliveryController {

  private final DeliveryService deliveries;

  DeliveryController(DeliveryService deliveries) {
    this.deliveries = deliveries;
  }

  /** The cursor is the ID of the last delivery of the previous page. */
  @GetMapping
  DeliveryPage list(
      @AuthenticationPrincipal MerchantProfile merchant,
      @RequestParam(required = false) String endpointId,
      @RequestParam(required = false) Delivery.Status status,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "20") @Min(1) @Max(100) int limit) {
    var filter =
        new Filter(
            endpointId == null ? null : EndpointController.id(endpointId),
            status,
            cursor == null ? null : id(cursor));
    var page = deliveries.list(merchant.id(), filter, limit);
    return new DeliveryPage(
        page.items().stream().map(DeliveryResponse::from).toList(),
        page.next() == null ? null : PublicId.WEBHOOK_DELIVERY.encode(page.next()));
  }

  @GetMapping("/{deliveryId}")
  DeliveryResponse get(
      @AuthenticationPrincipal MerchantProfile merchant, @PathVariable String deliveryId) {
    return DeliveryResponse.from(deliveries.get(merchant.id(), id(deliveryId)));
  }

  @PostMapping("/{deliveryId}/replay")
  @ResponseStatus(HttpStatus.ACCEPTED)
  DeliveryResponse replay(
      @AuthenticationPrincipal MerchantProfile merchant, @PathVariable String deliveryId) {
    return DeliveryResponse.from(deliveries.replay(merchant, id(deliveryId)));
  }

  private static UUID id(String deliveryId) {
    return PublicId.WEBHOOK_DELIVERY.decode(deliveryId).orElseThrow(DeliveryService::notFound);
  }
}
