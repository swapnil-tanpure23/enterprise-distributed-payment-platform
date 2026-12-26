package com.example.merchant.adapter.inbound.rest;

import com.example.merchant.adapter.inbound.rest.MerchantDtos.CredentialList;
import com.example.merchant.adapter.inbound.rest.MerchantDtos.CredentialResponse;
import com.example.merchant.adapter.inbound.rest.MerchantDtos.IssuedCredentialResponse;
import com.example.merchant.adapter.inbound.rest.MerchantDtos.LimitsRequest;
import com.example.merchant.adapter.inbound.rest.MerchantDtos.MerchantResponse;
import com.example.merchant.adapter.inbound.rest.MerchantDtos.RegisterRequest;
import com.example.merchant.adapter.inbound.rest.MerchantDtos.RotateRequest;
import com.example.merchant.adapter.inbound.rest.MerchantDtos.StatusRequest;
import com.example.merchant.application.CredentialService;
import com.example.merchant.application.MerchantService;
import com.example.merchant.application.MerchantService.RegisterMerchant;
import com.example.merchant.domain.exception.MerchantException;
import com.example.merchant.domain.exception.MerchantException.Reason;
import com.example.merchant.domain.model.MerchantLimits;
import com.example.platform.kernel.PublicId;
import jakarta.validation.Valid;
import java.net.URI;
import java.security.Principal;
import java.time.Duration;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/merchants")
class MerchantController {

  private final MerchantService merchants;
  private final CredentialService credentials;

  MerchantController(MerchantService merchants, CredentialService credentials) {
    this.merchants = merchants;
    this.credentials = credentials;
  }

  @PostMapping
  ResponseEntity<MerchantResponse> register(
      @Valid @RequestBody RegisterRequest request, Principal principal) {
    var command =
        new RegisterMerchant(
            request.externalReference(),
            request.legalName(),
            request.displayName(),
            request.defaultCurrency(),
            new MerchantLimits(request.perTransactionLimitMinor(), request.dailyLimitMinor()));
    var body = MerchantResponse.from(merchants.register(command, principal.getName()));
    return ResponseEntity.created(URI.create("/api/v1/merchants/" + body.merchantId())).body(body);
  }

  @GetMapping("/{merchantId}")
  MerchantResponse get(@PathVariable String merchantId) {
    return MerchantResponse.from(merchants.get(merchant(merchantId)));
  }

  @PutMapping("/{merchantId}/status")
  MerchantResponse changeStatus(
      @PathVariable String merchantId,
      @Valid @RequestBody StatusRequest request,
      Principal principal) {
    return MerchantResponse.from(
        merchants.changeStatus(merchant(merchantId), request.status(), principal.getName()));
  }

  @PutMapping("/{merchantId}/limits")
  MerchantResponse changeLimits(
      @PathVariable String merchantId,
      @Valid @RequestBody LimitsRequest request,
      Principal principal) {
    var limits = new MerchantLimits(request.perTransactionLimitMinor(), request.dailyLimitMinor());
    return MerchantResponse.from(
        merchants.changeLimits(merchant(merchantId), limits, principal.getName()));
  }

  @GetMapping("/{merchantId}/credentials")
  CredentialList listCredentials(@PathVariable String merchantId) {
    return new CredentialList(
        credentials.list(merchant(merchantId)).stream().map(CredentialResponse::from).toList());
  }

  @PostMapping("/{merchantId}/credentials")
  @ResponseStatus(HttpStatus.CREATED)
  IssuedCredentialResponse issueCredential(@PathVariable String merchantId, Principal principal) {
    return IssuedCredentialResponse.from(
        credentials.issue(merchant(merchantId), principal.getName()));
  }

  @PostMapping("/{merchantId}/credentials/{credentialId}/rotate")
  @ResponseStatus(HttpStatus.CREATED)
  IssuedCredentialResponse rotateCredential(
      @PathVariable String merchantId,
      @PathVariable String credentialId,
      @Valid @RequestBody RotateRequest request,
      Principal principal) {
    return IssuedCredentialResponse.from(
        credentials.rotate(
            merchant(merchantId),
            credential(credentialId),
            Duration.ofSeconds(request.gracePeriodSeconds()),
            principal.getName()));
  }

  @DeleteMapping("/{merchantId}/credentials/{credentialId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void revokeCredential(
      @PathVariable String merchantId, @PathVariable String credentialId, Principal principal) {
    credentials.revoke(merchant(merchantId), credential(credentialId), principal.getName());
  }

  private static UUID merchant(String id) {
    return PublicId.MERCHANT
        .decode(id)
        .orElseThrow(
            () -> new MerchantException(Reason.MERCHANT_NOT_FOUND, "No such merchant exists."));
  }

  private static UUID credential(String id) {
    return PublicId.CREDENTIAL
        .decode(id)
        .orElseThrow(
            () -> new MerchantException(Reason.CREDENTIAL_NOT_FOUND, "No such credential exists."));
  }
}
