package com.example.notification.application;

import com.example.notification.domain.exception.NotificationException;
import com.example.notification.domain.exception.NotificationException.Reason;
import com.example.notification.domain.model.Endpoint;
import com.example.notification.domain.model.Endpoint.Status;
import com.example.notification.domain.policy.WebhookUrl;
import com.example.notification.domain.port.AuditLog;
import com.example.notification.domain.port.Deliveries;
import com.example.notification.domain.port.Endpoints;
import com.example.notification.domain.port.Endpoints.Secrets;
import com.example.notification.domain.port.SecretVault;
import com.example.notification.domain.port.WebhookSender;
import com.example.platform.kernel.UuidV7;
import com.example.platform.merchant.MerchantProfile;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** Lets merchants manage where their webhooks go. Every change is audited. */
@Service
public class EndpointService {

  /** {@code secret} is shown this once and cannot be read again. */
  public record WithSecret(Endpoint endpoint, String secret) {}

  /** What has to be sent to verify an endpoint. */
  private record Challenge(Endpoint endpoint, Secrets secrets) {}

  private static final String TARGET = "WEBHOOK_ENDPOINT";

  private final Endpoints endpoints;
  private final Deliveries deliveries;
  private final SecretVault vault;
  private final WebhookSigner signer;
  private final WebhookSender sender;
  private final AuditLog audit;
  private final TransactionTemplate transactions;
  private final WebhookProperties properties;
  private final ObjectMapper json;
  private final Clock clock;

  public EndpointService(
      Endpoints endpoints,
      Deliveries deliveries,
      SecretVault vault,
      WebhookSigner signer,
      WebhookSender sender,
      AuditLog audit,
      TransactionTemplate transactions,
      WebhookProperties properties,
      ObjectMapper json,
      Clock clock) {
    this.endpoints = endpoints;
    this.deliveries = deliveries;
    this.vault = vault;
    this.signer = signer;
    this.sender = sender;
    this.audit = audit;
    this.transactions = transactions;
    this.properties = properties;
    this.json = json;
    this.clock = clock;
  }

  @Transactional
  public WithSecret create(MerchantProfile merchant, String url) {
    WebhookUrl.check(url, properties.allowInsecureTargets());
    endpoints.lockMerchant(merchant.id());
    if (endpoints.count(merchant.id()) >= properties.maxEndpointsPerMerchant()) {
      throw new NotificationException(
          Reason.TOO_MANY_ENDPOINTS,
          "A merchant can have " + properties.maxEndpointsPerMerchant() + " webhook endpoints.");
    }
    Instant now = now();
    var endpoint =
        new Endpoint(
            UuidV7.generate(now), merchant.id(), url, Status.PENDING_VERIFICATION, null, now, now);
    byte[] secret = WebhookSigner.newSecret();
    if (!endpoints.insert(endpoint, vault.encrypt(endpoint.id(), secret))) {
      throw new NotificationException(
          Reason.DUPLICATE_ENDPOINT, "A webhook endpoint with this URL already exists.");
    }
    record(merchant, "WEBHOOK_ENDPOINT_CREATED", endpoint.id(), Map.of("url", url));
    return new WithSecret(endpoint, WebhookSigner.display(secret));
  }

  @Transactional(readOnly = true)
  public List<Endpoint> list(UUID merchantId) {
    return endpoints.list(merchantId);
  }

  @Transactional(readOnly = true)
  public Endpoint get(UUID merchantId, UUID id) {
    return endpoints.find(merchantId, id).orElseThrow(EndpointService::notFound);
  }

  /**
   * Asks the endpoint to repeat a random value. This proves that whoever runs it wants our
   * webhooks, so nobody can direct them at someone else's server.
   */
  public Endpoint verify(MerchantProfile merchant, UUID id) {
    Challenge challenge = transactions.execute(tx -> prepare(merchant, id));
    if (challenge.endpoint().status() == Status.ACTIVE) {
      return challenge.endpoint();
    }
    // No transaction is open while the merchant's server is called.
    challenge(challenge);
    return transactions.execute(
        tx -> {
          Endpoint current = lock(merchant.id(), id);
          if (current.status() == Status.PENDING_VERIFICATION) {
            endpoints.activate(id, now());
            record(merchant, "WEBHOOK_ENDPOINT_VERIFIED", id, Map.of());
          }
          return get(merchant.id(), id);
        });
  }

  @Transactional
  public WithSecret rotateSecret(MerchantProfile merchant, UUID id) {
    lock(merchant.id(), id);
    byte[] secret = WebhookSigner.newSecret();
    Instant now = now();
    Instant overlapEnds = now.plus(properties.secretOverlap());
    endpoints.rotateSecret(id, vault.encrypt(id, secret), overlapEnds, now);
    record(merchant, "WEBHOOK_SECRET_ROTATED", id, Map.of());
    return new WithSecret(get(merchant.id(), id), WebhookSigner.display(secret));
  }

  /** Whatever was still to be delivered to the endpoint is cancelled. */
  @Transactional
  public void delete(MerchantProfile merchant, UUID id) {
    lock(merchant.id(), id);
    Instant now = now();
    endpoints.delete(id, now);
    deliveries.cancelPending(id, now);
    record(merchant, "WEBHOOK_ENDPOINT_DELETED", id, Map.of());
  }

  public static NotificationException notFound() {
    return new NotificationException(Reason.ENDPOINT_NOT_FOUND, "No such webhook endpoint exists.");
  }

  private Challenge prepare(MerchantProfile merchant, UUID id) {
    Endpoint endpoint = lock(merchant.id(), id);
    Instant now = now();
    if (endpoint.status() == Status.PENDING_VERIFICATION
        && !endpoints.startVerification(id, now, properties.verificationInterval())) {
      throw new NotificationException(
          Reason.VERIFICATION_TOO_SOON,
          "Wait "
              + properties.verificationInterval().toSeconds()
              + " seconds between verifications.");
    }
    return new Challenge(endpoint, endpoints.secrets(id, now));
  }

  private void challenge(Challenge challenge) {
    UUID id = challenge.endpoint().id();
    Instant now = now();
    String expected = UUID.randomUUID().toString();
    String body =
        write(new WebhookBody("webhook.verification", now, Map.of("challenge", expected)));
    var headers = signer.headers(id, UuidV7.generate(now), challenge.secrets(), body);
    var result = sender.send(URI.create(challenge.endpoint().url()), headers, body, true);
    if (!result.accepted()) {
      throw failed("The endpoint did not accept it: " + result.errorCode() + ".");
    }
    if (!expected.equals(answer(result.body()))) {
      throw failed("The answer must be JSON that repeats data.challenge as \"challenge\".");
    }
  }

  private String answer(String body) {
    try {
      return json.readTree(body == null ? "" : body).path("challenge").asText();
    } catch (JsonProcessingException e) {
      return "";
    }
  }

  private static NotificationException failed(String why) {
    return new NotificationException(Reason.VERIFICATION_FAILED, "Verification failed. " + why);
  }

  private Endpoint lock(UUID merchantId, UUID id) {
    return endpoints.findForUpdate(merchantId, id).orElseThrow(EndpointService::notFound);
  }

  private void record(
      MerchantProfile merchant, String action, UUID id, Map<String, Object> detail) {
    audit.record("api-key:" + merchant.keyPrefix(), action, TARGET, id, detail);
  }

  private String write(WebhookBody body) {
    try {
      return json.writeValueAsString(body);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("The webhook is not serializable", e);
    }
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
  }
}
