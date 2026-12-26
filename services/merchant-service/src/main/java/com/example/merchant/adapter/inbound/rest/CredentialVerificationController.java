package com.example.merchant.adapter.inbound.rest;

import com.example.merchant.adapter.inbound.rest.MerchantDtos.VerifiedMerchant;
import com.example.merchant.adapter.inbound.rest.MerchantDtos.VerifyRequest;
import com.example.merchant.adapter.inbound.rest.MerchantDtos.VerifyResponse;
import com.example.merchant.application.CredentialService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service only. An invalid key is a normal 200 answer, so callers can tell it apart from
 * a wrong URL or a broken deployment.
 */
@RestController
class CredentialVerificationController {

  private final CredentialService credentials;

  CredentialVerificationController(CredentialService credentials) {
    this.credentials = credentials;
  }

  @PostMapping("/internal/v1/credentials/verify")
  VerifyResponse verify(@Valid @RequestBody VerifyRequest request) {
    return credentials
        .verify(request.apiKey())
        .map(m -> new VerifyResponse(true, VerifiedMerchant.from(m)))
        .orElseGet(() -> new VerifyResponse(false, null));
  }
}
