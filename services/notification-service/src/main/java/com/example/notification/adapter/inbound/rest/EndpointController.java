package com.example.notification.adapter.inbound.rest;

import com.example.notification.adapter.inbound.rest.WebhookDtos.CreateEndpointRequest;
import com.example.notification.adapter.inbound.rest.WebhookDtos.EndpointList;
import com.example.notification.adapter.inbound.rest.WebhookDtos.EndpointResponse;
import com.example.notification.application.EndpointService;
import com.example.platform.kernel.PublicId;
import com.example.platform.merchant.MerchantProfile;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/webhook-endpoints")
class EndpointController {

  private final EndpointService endpoints;

  EndpointController(EndpointService endpoints) {
    this.endpoints = endpoints;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  EndpointResponse create(
      @AuthenticationPrincipal MerchantProfile merchant,
      @Valid @RequestBody CreateEndpointRequest request) {
    return EndpointResponse.from(endpoints.create(merchant, request.url()));
  }

  @GetMapping
  EndpointList list(@AuthenticationPrincipal MerchantProfile merchant) {
    return new EndpointList(
        endpoints.list(merchant.id()).stream().map(EndpointResponse::from).toList());
  }

  @GetMapping("/{endpointId}")
  EndpointResponse get(
      @AuthenticationPrincipal MerchantProfile merchant, @PathVariable String endpointId) {
    return EndpointResponse.from(endpoints.get(merchant.id(), id(endpointId)));
  }

  @PostMapping("/{endpointId}/verify")
  EndpointResponse verify(
      @AuthenticationPrincipal MerchantProfile merchant, @PathVariable String endpointId) {
    return EndpointResponse.from(endpoints.verify(merchant, id(endpointId)));
  }

  @PostMapping("/{endpointId}/rotate-secret")
  EndpointResponse rotateSecret(
      @AuthenticationPrincipal MerchantProfile merchant, @PathVariable String endpointId) {
    return EndpointResponse.from(endpoints.rotateSecret(merchant, id(endpointId)));
  }

  @DeleteMapping("/{endpointId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void delete(@AuthenticationPrincipal MerchantProfile merchant, @PathVariable String endpointId) {
    endpoints.delete(merchant, id(endpointId));
  }

  static UUID id(String endpointId) {
    return PublicId.WEBHOOK_ENDPOINT.decode(endpointId).orElseThrow(EndpointService::notFound);
  }
}
