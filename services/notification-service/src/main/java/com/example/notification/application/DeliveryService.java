package com.example.notification.application;

import com.example.notification.domain.exception.NotificationException;
import com.example.notification.domain.exception.NotificationException.Reason;
import com.example.notification.domain.model.Attempt;
import com.example.notification.domain.model.Delivery;
import com.example.notification.domain.model.Endpoint;
import com.example.notification.domain.policy.Backoff;
import com.example.notification.domain.port.AuditLog;
import com.example.notification.domain.port.Deliveries;
import com.example.notification.domain.port.Deliveries.Claimed;
import com.example.notification.domain.port.Deliveries.Filter;
import com.example.notification.domain.port.Deliveries.NewDelivery;
import com.example.notification.domain.port.Endpoints;
import com.example.notification.domain.port.WebhookSender;
import com.example.platform.kernel.CorrelationId;
import com.example.platform.kernel.UuidV7;
import com.example.platform.merchant.MerchantProfile;
import com.example.platform.messaging.BackgroundWork;
import com.example.platform.messaging.Inbox;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Delivers events to merchants at least once, in no guaranteed order.
 *
 * <p>Events only add rows to a queue in the database. Sending happens later and apart from it, so
 * an endpoint that is down delays neither other endpoints nor payments. No transaction is open
 * while a merchant's server is called.
 */
@Service
public class DeliveryService {

  public record Details(Delivery delivery, List<Attempt> attempts) {}

  /** {@code next} continues the list, or is null at its end. */
  public record Page(List<Delivery> items, UUID next) {}

  private static final Logger LOG = LoggerFactory.getLogger(DeliveryService.class);
  private static final String CONSUMER = "webhooks";

  private final Endpoints endpoints;
  private final Deliveries deliveries;
  private final WebhookSigner signer;
  private final WebhookSender sender;
  private final AuditLog audit;
  private final Inbox inbox;
  private final BackgroundWork background;
  private final TransactionTemplate transactions;
  private final WebhookProperties properties;
  private final Backoff backoff;
  private final MeterRegistry meters;
  private final ObjectMapper json;
  private final Clock clock;

  public DeliveryService(
      Endpoints endpoints,
      Deliveries deliveries,
      WebhookSigner signer,
      WebhookSender sender,
      AuditLog audit,
      Inbox inbox,
      BackgroundWork background,
      TransactionTemplate transactions,
      WebhookProperties properties,
      MeterRegistry meters,
      ObjectMapper json,
      Clock clock) {
    this.endpoints = endpoints;
    this.deliveries = deliveries;
    this.signer = signer;
    this.sender = sender;
    this.audit = audit;
    this.inbox = inbox;
    this.background = background;
    this.transactions = transactions;
    this.properties = properties;
    this.backoff = new Backoff(properties.initialBackoff(), properties.maxBackoff());
    this.meters = meters;
    this.json = json;
    this.clock = clock;
  }

  /** Queues an event for every active endpoint of the merchant. */
  @Transactional
  public void enqueue(UUID eventId, UUID merchantId, WebhookBody body) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return;
    }
    Instant now = now();
    String payload = write(body);
    for (UUID endpointId : endpoints.activeForShare(merchantId)) {
      deliveries.insert(
          new NewDelivery(
              UuidV7.generate(now),
              endpointId,
              merchantId,
              eventId,
              body.type(),
              payload,
              CorrelationId.current(),
              background.currentTrace(),
              now));
    }
  }

  public List<Claimed> claim(int limit) {
    return deliveries.claim(limit, properties.concurrencyPerEndpoint(), properties.lease());
  }

  /** Makes one attempt at a claimed delivery and saves what came of it. */
  public void attempt(Claimed claim) {
    background.run(
        "webhook delivery", claim.correlationId(), claim.traceparent(), () -> send(claim));
  }

  private void send(Claimed claim) {
    var headers =
        signer.headers(claim.endpointId(), claim.eventId(), claim.secrets(), claim.payload());
    Instant startedAt = now();
    long started = System.nanoTime();
    var result = sender.send(URI.create(claim.url()), headers, claim.payload(), false);
    var attempt =
        new Attempt(
            claim.number(),
            startedAt,
            Duration.ofNanos(System.nanoTime() - started),
            result.httpStatus(),
            result.errorCode());
    String outcome = result.accepted() ? "DELIVERED" : result.errorCode();
    meters.counter("webhook.attempts", "result", outcome).increment();
    boolean saved = Boolean.TRUE.equals(transactions.execute(tx -> save(claim, attempt)));
    if (!saved) {
      LOG.warn("Delivery {} was cancelled or taken over during an attempt", claim.id());
    }
  }

  private boolean save(Claimed claim, Attempt attempt) {
    deliveries.recordAttempt(claim.id(), attempt);
    if (attempt.errorCode() == null) {
      return deliveries.delivered(claim, attempt);
    }
    if (claim.roundAttempt() >= properties.maxAttempts()) {
      LOG.warn(
          "Delivery {} failed for good after {} attempts: {}",
          claim.id(),
          claim.roundAttempt(),
          attempt.errorCode());
      return deliveries.failed(claim, attempt);
    }
    Duration delay = backoff.after(claim.roundAttempt(), ThreadLocalRandom.current().nextDouble());
    return deliveries.retryLater(claim, attempt, delay);
  }

  @Transactional(readOnly = true)
  public Page list(UUID merchantId, Filter filter, int limit) {
    List<Delivery> found = deliveries.search(merchantId, filter, limit + 1);
    return found.size() <= limit
        ? new Page(found, null)
        : new Page(found.subList(0, limit), found.get(limit - 1).id());
  }

  @Transactional(readOnly = true)
  public Details get(UUID merchantId, UUID id) {
    Delivery delivery = find(merchantId, id);
    return new Details(delivery, deliveries.attempts(id));
  }

  /**
   * Sends a finished delivery again, with the same content and ID. Merchants can only replay their
   * own, and every replay is audited with the API key that asked for it.
   */
  @Transactional
  public Delivery replay(MerchantProfile merchant, UUID id) {
    Delivery delivery = find(merchant.id(), id);
    // Locked in the same order as when an endpoint is deleted: first the endpoint.
    boolean active =
        endpoints
            .findForUpdate(merchant.id(), delivery.endpointId())
            .filter(e -> e.status() == Endpoint.Status.ACTIVE)
            .isPresent();
    if (!active) {
      throw new NotificationException(
          Reason.ENDPOINT_NOT_ACTIVE, "The endpoint of this delivery no longer exists.");
    }
    if (!deliveries.replay(id, now())) {
      throw new NotificationException(
          Reason.DELIVERY_PENDING, "This delivery is still being attempted.");
    }
    audit.record(
        "api-key:" + merchant.keyPrefix(),
        "WEBHOOK_DELIVERY_REPLAYED",
        "WEBHOOK_DELIVERY",
        id,
        Map.of("previousStatus", delivery.status().name(), "attempts", delivery.attempts()));
    return find(merchant.id(), id);
  }

  public static NotificationException notFound() {
    return new NotificationException(Reason.DELIVERY_NOT_FOUND, "No such webhook delivery exists.");
  }

  private Delivery find(UUID merchantId, UUID id) {
    return deliveries.find(merchantId, id).orElseThrow(DeliveryService::notFound);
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
