package com.example.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.data.Offset.offset;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.notification.Receiver.Request;
import com.example.notification.Receiver.Site;
import com.example.notification.domain.model.Attempt;
import com.example.notification.domain.port.Deliveries;
import com.example.platform.kernel.PublicId;
import com.example.platform.test.MerchantServiceStub;
import com.example.platform.test.MerchantServiceStub.Merchant;
import com.example.platform.test.OpenApiContract;
import com.example.platform.test.TestDatabase;
import com.example.platform.test.TestKafka;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** From the published events to the merchant's server, over real Kafka, PostgreSQL and HTTP. */
@SpringBootTest(
    properties = {
      "management.server.port=",
      "LOG_FORMAT=",
      "app.webhooks.concurrency=6",
      "app.webhooks.max-backoff=200ms"
    })
@AutoConfigureMockMvc
@AutoConfigureObservability
class WebhookTest {

  private static final MerchantServiceStub MERCHANTS = new MerchantServiceStub();
  private static final Receiver RECEIVER = new Receiver();
  private static final OpenApiContract CONTRACT =
      OpenApiContract.load("notification-service.v1.yaml");
  private static final String ENDPOINTS = "/api/v1/webhook-endpoints";
  private static final String DELIVERIES = "/api/v1/webhook-deliveries";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private Deliveries deliveries;

  private final Merchant merchant = MERCHANTS.merchant(1_000_000, 10_000_000);
  private final Site site = RECEIVER.site(UUID.randomUUID().toString());

  private record Endpoint(String id, String secret) {}

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "notification_test");
    registry.add("MERCHANT_SERVICE_URL", MERCHANTS::baseUrl);
    registry.add("NOTIFICATION_SERVICE_PASSWORD", () -> "test-only-password");
    registry.add("KAFKA_BOOTSTRAP_SERVERS", TestKafka::bootstrapServers);
    registry.add("WEBHOOK_SECRETS_KEY", () -> Base64.getEncoder().encodeToString(new byte[32]));
    registry.add("WEBHOOK_ALLOW_INSECURE_TARGETS", () -> "true"); // The receiver runs on localhost.
    registry.add("WEBHOOK_INITIAL_BACKOFF", () -> "50ms");
    registry.add("WEBHOOK_MAX_ATTEMPTS", () -> "3");
    registry.add("WEBHOOK_TIMEOUT", () -> "1500ms");
    registry.add("WEBHOOK_LEASE", () -> "5s");
  }

  // --- Delivery and signature ---

  @Test
  void paymentAndRefundReachTheMerchantSigned() throws Exception {
    Endpoint endpoint = active(site);

    UUID payment = publish("payment.status.changed");
    UUID refund = publish("refund.status.changed");

    awaitReceived(site, 2);
    Request first = received(site, payment);
    Request second = received(site, refund);
    CONTRACT.assertMatches("WebhookBody", first.body());
    CONTRACT.assertMatches("WebhookBody", second.body());
    assertThat(JsonPath.<String>read(first.body(), "$.type")).isEqualTo("payment.captured");
    assertThat(JsonPath.<String>read(first.body(), "$.data.merchantReference"))
        .isEqualTo("ORDER-2026-00091");
    assertThat(JsonPath.<String>read(second.body(), "$.type")).isEqualTo("refund.succeeded");
    assertThat(JsonPath.<Integer>read(second.body(), "$.data.amount")).isEqualTo(2_500);
    assertThat(first.body())
        .as("internal IDs stay internal")
        .doesNotContain(merchant.id().toString())
        .doesNotContain("merchantId");
    assertThat(first.signature()).isEqualTo(sign(endpoint.secret(), first));
    assertThat(Long.parseLong(first.timestamp()))
        .isCloseTo(Instant.now().getEpochSecond(), offset(30L));
  }

  @Test
  void repeatedEventIsDeliveredOnceToEachEndpoint() throws Exception {
    Site other = RECEIVER.site(UUID.randomUUID().toString());
    active(site);
    active(other);
    String event = event("payment.status.changed", UUID.randomUUID(), merchant);

    send("payment.events.v1", event);
    send("payment.events.v1", event);
    publish("refund.status.changed");

    awaitReceived(site, 2);
    awaitReceived(other, 2);
    assertThat(site.received).hasSize(2);
    assertThat(other.received).hasSize(2);
  }

  @Test
  void merchantGetsOnlyItsOwnWebhooks() throws Exception {
    active(site);
    Merchant other = MERCHANTS.merchant(1_000_000, 10_000_000);

    send("payment.events.v1", event("payment.status.changed", UUID.randomUUID(), other));
    UUID own = publish("payment.status.changed");

    awaitReceived(site, 1);
    assertThat(site.received).extracting(Request::id).containsExactly(PublicId.EVENT.encode(own));
  }

  // --- Retries ---

  @Test
  void endpointThatFailsAndRecoversGetsTheSameWebhook() throws Exception {
    Endpoint endpoint = active(site);
    site.statuses.addAll(List.of(500, 503));

    UUID event = publish("payment.status.changed");

    awaitStatus(event, "DELIVERED");
    assertThat(site.received).hasSize(3);
    assertThat(site.received.stream().map(Request::id).distinct()).hasSize(1);
    assertThat(site.received.stream().map(Request::body).distinct()).hasSize(1);
    assertThat(site.received)
        .allSatisfy(r -> assertThat(r.signature()).isEqualTo(sign(endpoint.secret(), r)));
    var details = send(get(DELIVERIES + "/" + deliveryId(event)));
    CONTRACT.assertMatches("WebhookDelivery", details.getContentAsString());
    assertThat(this.<List<Integer>>read(details, "$.attempts[*].httpStatus"))
        .containsExactly(500, 503, 200);
    assertThat(this.<String>read(details, "$.attempts[0].errorCode")).isEqualTo("HTTP_ERROR");
    assertThat(this.<Integer>read(details, "$.lastHttpStatus")).isEqualTo(200);
  }

  @Test
  void silentEndpointIsATimeoutAndIsRetried() throws Exception {
    active(site);
    site.delay = 1_800;
    UUID event = publish("payment.status.changed");
    awaitReceived(site, 1);
    site.delay = 0;

    awaitStatus(event, "DELIVERED");

    var details = send(get(DELIVERIES + "/" + deliveryId(event)));
    assertThat(this.<String>read(details, "$.attempts[0].errorCode")).isEqualTo("TIMEOUT");
    assertThat(this.<Integer>read(details, "$.attemptCount")).isEqualTo(2);
  }

  @Test
  void slowEndpointCannotHoldUpOthers() throws Exception {
    active(site);
    site.delay = 1_000;
    Merchant other = MERCHANTS.merchant(1_000_000, 10_000_000);
    Site fast = RECEIVER.site(UUID.randomUUID().toString());
    active(other, fast);
    for (int i = 0; i < 12; i++) {
      publish("payment.status.changed");
    }
    awaitReceived(site, 1);

    send("payment.events.v1", event("payment.status.changed", UUID.randomUUID(), other));

    awaitReceived(fast, 1);
    assertThat(site.received).as("the slow one is still busy").hasSizeLessThan(12);
    awaitReceived(site, 12);
    assertThat(site.mostAtOnce).hasValueLessThanOrEqualTo(2);
  }

  @Test
  void backlogIsWorkedOffWithoutWaitingForTheNextPoll() throws Exception {
    active(site);
    site.always = 500;
    for (int i = 0; i < 60; i++) {
      publish("payment.status.changed");
    }
    long started = System.nanoTime();

    awaitReceived(site, 180);

    // Two at a time and one poll every 500 ms would take 45 seconds.
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(12));
    assertThat(site.mostAtOnce).hasValueLessThanOrEqualTo(2);
  }

  // --- Failures and replay ---

  @Test
  void deliveryFailsAfterTheLastAttemptAndCanBeReplayed() throws Exception {
    active(site);
    site.always = 500;
    UUID event = publish("payment.status.changed");
    awaitStatus(event, "FAILED");
    assertThat(site.received).hasSize(3);
    String delivery = deliveryId(event);
    site.always = 200;

    var replay = send(post(DELIVERIES + "/" + delivery + "/replay"));

    assertThat(replay.getStatus()).isEqualTo(202);
    CONTRACT.assertMatches("WebhookDelivery", replay.getContentAsString());
    awaitStatus(event, "DELIVERED");
    assertThat(site.received).hasSize(4);
    assertThat(site.received.getLast().id()).isEqualTo(site.received.getFirst().id());
    assertThat(site.received.getLast().body()).isEqualTo(site.received.getFirst().body());
    var details = send(get(DELIVERIES + "/" + delivery));
    assertThat(this.<List<Integer>>read(details, "$.attempts[*].number"))
        .containsExactly(1, 2, 3, 4);
  }

  @Test
  void replayGetsAllAttemptsAgainAndIsAuditedWithTheKeyThatAskedForIt() throws Exception {
    active(site);
    UUID event = publish("payment.status.changed");
    awaitStatus(event, "DELIVERED");
    site.always = 500;

    send(post(DELIVERIES + "/" + deliveryId(event) + "/replay"));
    awaitStatus(event, "FAILED");

    assertThat(site.received).hasSize(4);
    UUID id = PublicId.WEBHOOK_DELIVERY.decode(deliveryId(event)).orElseThrow();
    assertThat(audit(id))
        .containsExactly("api-key:" + prefix(merchant) + " WEBHOOK_DELIVERY_REPLAYED DELIVERED 1");
  }

  @Test
  void anotherMerchantCanNeitherSeeNorReplayADelivery() throws Exception {
    active(site);
    UUID event = publish("payment.status.changed");
    awaitStatus(event, "DELIVERED");
    String url = DELIVERIES + "/" + deliveryId(event);
    Merchant other = MERCHANTS.merchant(1_000_000, 10_000_000);

    assertProblem(send(other, get(url)), 404, "DELIVERY_NOT_FOUND");
    assertProblem(send(other, post(url + "/replay")), 404, "DELIVERY_NOT_FOUND");
    assertThat(this.<List<Object>>read(send(other, get(DELIVERIES)), "$.items")).isEmpty();
    assertThat(mvc.perform(post(url + "/replay")).andReturn().getResponse().getStatus())
        .isEqualTo(401);

    UUID id = PublicId.WEBHOOK_DELIVERY.decode(deliveryId(event)).orElseThrow();
    assertThat(audit(id)).isEmpty();
    assertThat(site.received).hasSize(1);
  }

  @Test
  void pendingDeliveryCannotBeReplayed() throws Exception {
    active(site);
    site.delay = 1_000;
    UUID event = publish("payment.status.changed");
    awaitReceived(site, 1);

    assertProblem(
        send(post(DELIVERIES + "/" + deliveryId(event) + "/replay")), 409, "DELIVERY_PENDING");
  }

  @Test
  void simultaneousReplaysCountOnce() throws Exception {
    active(site);
    UUID event = publish("payment.status.changed");
    awaitStatus(event, "DELIVERED");
    site.delay = 500;
    String url = DELIVERIES + "/" + deliveryId(event) + "/replay";

    List<Integer> statuses = concurrently(6, () -> send(post(url)).getStatus());

    assertThat(statuses).filteredOn(s -> s == 202).hasSize(1);
    assertThat(statuses).filteredOn(s -> s == 409).hasSize(5);
  }

  @Test
  void auditLogCannotBeRewritten() throws Exception {
    active(site);

    assertThatThrownBy(() -> jdbc.sql("UPDATE audit_log SET actor = 'someone else'").update())
        .hasMessageContaining("append-only");
    assertThatThrownBy(() -> jdbc.sql("DELETE FROM audit_log").update())
        .hasMessageContaining("append-only");
  }

  // --- Interrupted workers ---

  @Test
  void deliveryOfADeadWorkerIsTakenOverAndItsLateResultIgnored() throws Exception {
    active(site);
    UUID event = UUID.randomUUID();
    site.always = 500;
    send("payment.events.v1", event("payment.status.changed", event, merchant));
    awaitStatus(event, "FAILED");
    UUID id = PublicId.WEBHOOK_DELIVERY.decode(deliveryId(event)).orElseThrow();
    site.always = 200;
    site.received.clear();
    // As if a worker had claimed it, and then its process had died.
    jdbc.sql(
            """
            UPDATE webhook_deliveries
            SET status = 'PENDING', in_flight = TRUE, round_attempts = 1, version = version + 1,
                attempt_count = 10, next_attempt_at = now() + interval '1 second'
            WHERE id = :id
            """)
        .param("id", id)
        .update();
    long version = version(id);

    awaitStatus(event, "DELIVERED");

    assertThat(site.received).hasSize(1);
    assertThat(version(id)).isEqualTo(version + 1);
    var claim =
        new Deliveries.Claimed(id, id, event, site.url, null, "{}", 10, 1, version, "c", null);
    var attempt = new Attempt(10, Instant.now(), Duration.ZERO, null, "TIMEOUT");
    assertThat(deliveries.failed(claim, attempt)).isFalse();
    assertThat(status(event)).isEqualTo("DELIVERED");
  }

  // --- Endpoints ---

  @Test
  void endpointReceivesNothingUntilItIsVerified() throws Exception {
    var created = create(merchant, site.url);
    assertThat(created.getStatus()).isEqualTo(201);
    CONTRACT.assertMatches("WebhookEndpointWithSecret", created.getContentAsString());
    assertThat(this.<String>read(created, "$.status")).isEqualTo("PENDING_VERIFICATION");
    UUID before = publish("payment.status.changed");
    awaitProcessed(before);

    var verified = send(post(ENDPOINTS + "/" + read(created, "$.endpointId") + "/verify"));

    assertThat(verified.getStatus()).as(verified.getContentAsString()).isEqualTo(200);
    CONTRACT.assertMatches("WebhookEndpoint", verified.getContentAsString());
    assertThat(this.<String>read(verified, "$.status")).isEqualTo("ACTIVE");
    UUID after = publish("payment.status.changed");
    awaitReceived(site, 1);
    assertThat(site.received).extracting(Request::id).containsExactly(PublicId.EVENT.encode(after));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {"200 | {}", "200 | not JSON", "200 | {\"challenge\":\"wrong\"}", "500 | {}"})
  void serverThatDoesNotRepeatTheChallengeStaysUnverified(int status, String answer)
      throws Exception {
    site.always = status;
    site.challengeAnswer = answer;
    String endpoint =
        ENDPOINTS + "/" + this.<String>read(create(merchant, site.url), "$.endpointId");

    assertProblem(send(post(endpoint + "/verify")), 422, "VERIFICATION_FAILED");
    assertProblem(send(post(endpoint + "/verify")), 429, "VERIFICATION_TOO_SOON");

    assertThat(this.<String>read(send(get(endpoint)), "$.status"))
        .isEqualTo("PENDING_VERIFICATION");
  }

  @Test
  void rotatedSecretsOverlap() throws Exception {
    Endpoint endpoint = active(site);

    var rotated = send(post(ENDPOINTS + "/" + endpoint.id() + "/rotate-secret"));

    CONTRACT.assertMatches("WebhookEndpointWithSecret", rotated.getContentAsString());
    String secret = read(rotated, "$.secret");
    assertThat(secret).isNotEqualTo(endpoint.secret());
    publish("payment.status.changed");
    awaitReceived(site, 1);
    Request request = site.received.getFirst();
    assertThat(request.signature())
        .isEqualTo(sign(secret, request) + " " + sign(endpoint.secret(), request));

    jdbc.sql(
            """
            UPDATE webhook_endpoints SET previous_secret_expires_at = now() - interval '1 second'
            WHERE id = :id
            """)
        .param("id", PublicId.WEBHOOK_ENDPOINT.decode(endpoint.id()).orElseThrow())
        .update();
    publish("payment.status.changed");
    awaitReceived(site, 2);
    assertThat(site.received.get(1).signature()).isEqualTo(sign(secret, site.received.get(1)));
  }

  @Test
  void secretIsShownOnceAndStoredEncrypted() throws Exception {
    Endpoint endpoint = active(site);
    byte[] raw = Base64.getDecoder().decode(endpoint.secret().substring("whsec_".length()));

    assertThat(send(get(ENDPOINTS)).getContentAsString()).doesNotContain("whsec_");
    assertThat(send(get(ENDPOINTS + "/" + endpoint.id())).getContentAsString())
        .doesNotContain("whsec_");
    byte[] stored =
        jdbc.sql("SELECT secret FROM webhook_endpoints WHERE id = :id")
            .param("id", PublicId.WEBHOOK_ENDPOINT.decode(endpoint.id()).orElseThrow())
            .query((rs, row) -> rs.getBytes(1))
            .single();
    assertThat(new String(stored, StandardCharsets.ISO_8859_1))
        .doesNotContain(new String(raw, StandardCharsets.ISO_8859_1));
  }

  @Test
  void deletedEndpointGetsNothingMoreAndForgetsItsSecret() throws Exception {
    Endpoint endpoint = active(site);
    site.always = 500;
    UUID event = publish("payment.status.changed");
    awaitReceived(site, 1);
    UUID id = PublicId.WEBHOOK_ENDPOINT.decode(endpoint.id()).orElseThrow();

    assertThat(send(delete(ENDPOINTS + "/" + endpoint.id())).getStatus()).isEqualTo(204);

    assertThat(status(event)).isIn("CANCELLED", "FAILED");
    awaitProcessed(publish("payment.status.changed"));
    assertThat(this.<List<Object>>read(send(get(DELIVERIES)), "$.items")).hasSize(1);
    assertProblem(
        send(post(DELIVERIES + "/" + deliveryId(event) + "/replay")), 409, "ENDPOINT_NOT_ACTIVE");
    assertProblem(send(get(ENDPOINTS + "/" + endpoint.id())), 404, "ENDPOINT_NOT_FOUND");
    assertThat(
            jdbc.sql("SELECT count(*) FROM webhook_endpoints WHERE id = :id AND secret IS NOT NULL")
                .param("id", id)
                .query(Long.class)
                .single())
        .isZero();
    assertThat(audit(id))
        .extracting(line -> line.split(" ")[1])
        .containsExactly(
            "WEBHOOK_ENDPOINT_CREATED", "WEBHOOK_ENDPOINT_VERIFIED", "WEBHOOK_ENDPOINT_DELETED");
    assertThat(create(merchant, site.url).getStatus()).as("the URL is free again").isEqualTo(201);
  }

  @Test
  void anotherMerchantsEndpointDoesNotExist() throws Exception {
    Endpoint endpoint = active(site);
    Merchant other = MERCHANTS.merchant(1_000_000, 10_000_000);
    String url = ENDPOINTS + "/" + endpoint.id();

    assertProblem(send(other, get(url)), 404, "ENDPOINT_NOT_FOUND");
    assertProblem(send(other, post(url + "/verify")), 404, "ENDPOINT_NOT_FOUND");
    assertProblem(send(other, post(url + "/rotate-secret")), 404, "ENDPOINT_NOT_FOUND");
    assertProblem(send(other, delete(url)), 404, "ENDPOINT_NOT_FOUND");
    assertProblem(
        send(other, get(DELIVERIES + "?endpointId=not-an-id")), 404, "ENDPOINT_NOT_FOUND");
  }

  @Test
  void urlIsUsedOnceAndTheNumberOfEndpointsIsLimited() throws Exception {
    create(merchant, site.url);
    assertProblem(create(merchant, site.url), 409, "DUPLICATE_ENDPOINT");

    List<Integer> statuses =
        concurrently(10, () -> create(merchant, site.url + "/" + UUID.randomUUID()).getStatus());

    assertThat(statuses).filteredOn(s -> s == 201).hasSize(4);
    assertThat(statuses).filteredOn(s -> s == 409).hasSize(6);
    var list = send(get(ENDPOINTS));
    CONTRACT.assertMatches("WebhookEndpointList", list.getContentAsString());
    assertThat(this.<List<Object>>read(list, "$.items")).hasSize(5);
  }

  @Test
  void deliveriesAreListedNewestFirstInPages() throws Exception {
    active(site);
    List<String> expected = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      UUID event = publish("payment.status.changed");
      awaitStatus(event, "DELIVERED");
      expected.addFirst(PublicId.EVENT.encode(event));
    }

    var first = send(get(DELIVERIES + "?limit=3&status=DELIVERED"));
    CONTRACT.assertMatches("WebhookDeliveryPage", first.getContentAsString());
    var second = send(get(DELIVERIES + "?limit=3&cursor=" + read(first, "$.nextCursor")));

    List<String> seen = new ArrayList<>(this.<List<String>>read(first, "$.items[*].eventId"));
    seen.addAll(this.<List<String>>read(second, "$.items[*].eventId"));
    assertThat(seen).containsExactlyElementsOf(expected);
    assertThat(second.getContentAsString()).doesNotContain("nextCursor");
    assertThat(this.<List<Object>>read(send(get(DELIVERIES + "?status=FAILED")), "$.items"))
        .isEmpty();
  }

  @Test
  void metricsShowHowDeliveriesAreGoing() throws Exception {
    active(site);
    awaitStatus(publish("payment.status.changed"), "DELIVERED");

    String metrics =
        mvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getContentAsString();

    assertThat(metrics)
        .contains(
            "webhook_attempts_total{result=\"DELIVERED\"}",
            "webhook_pending",
            "webhook_failed",
            "webhook_overdue_seconds");
  }

  // --- Helpers ---

  private Endpoint active(Site target) throws Exception {
    return active(merchant, target);
  }

  private Endpoint active(Merchant owner, Site target) throws Exception {
    var created = create(owner, target.url);
    assertThat(created.getStatus()).as(created.getContentAsString()).isEqualTo(201);
    Endpoint endpoint = new Endpoint(read(created, "$.endpointId"), read(created, "$.secret"));
    var verified = send(owner, post(ENDPOINTS + "/" + endpoint.id() + "/verify"));
    assertThat(verified.getStatus()).as(verified.getContentAsString()).isEqualTo(200);
    return endpoint;
  }

  private MockHttpServletResponse create(Merchant owner, String url) throws Exception {
    return send(
        owner,
        post(ENDPOINTS)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"url\":\"" + url + "\"}"));
  }

  private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
    return send(merchant, request);
  }

  private MockHttpServletResponse send(Merchant by, MockHttpServletRequestBuilder request)
      throws Exception {
    return mvc.perform(request.header("Authorization", "ApiKey " + by.apiKey()))
        .andReturn()
        .getResponse();
  }

  private UUID publish(String type) {
    UUID id = UUID.randomUUID();
    send(
        type.startsWith("refund") ? "refund.events.v1" : "payment.events.v1",
        event(type, id, merchant));
    return id;
  }

  private void send(String topic, String event) {
    kafka.send(topic, UUID.randomUUID().toString(), event).join();
  }

  private static String event(String type, UUID id, Merchant owner) {
    try (var in =
        WebhookTest.class.getResourceAsStream("/contracts/events/examples/" + type + ".v1.json")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .replaceFirst("7fda7b91-0e8f-4c0a-b71b-6f9e30d6f1\\d\\d", id.toString())
          .replace("2e5c1f0a-93b7-4d0e-8a55-0d7c6f1b9e34", owner.id().toString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Checks signatures independently of the code that makes them. */
  private static String sign(String secret, Request request) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(
          new SecretKeySpec(
              Base64.getDecoder().decode(secret.substring("whsec_".length())), "HmacSHA256"));
      String signed = request.id() + "." + request.timestamp() + "." + request.body();
      return "v1,"
          + Base64.getEncoder()
              .encodeToString(mac.doFinal(signed.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static <T> List<T> concurrently(int tasks, Callable<T> task) throws Exception {
    try (var executor = Executors.newFixedThreadPool(tasks)) {
      List<Callable<T>> all = new ArrayList<>();
      for (int i = 0; i < tasks; i++) {
        all.add(task);
      }
      List<T> results = new ArrayList<>();
      for (var future : executor.invokeAll(all)) {
        results.add(future.get());
      }
      return results;
    }
  }

  private static void awaitReceived(Site target, int count) {
    await().atMost(Duration.ofSeconds(15)).until(() -> target.received.size() >= count);
  }

  private void awaitProcessed(UUID event) {
    await()
        .atMost(Duration.ofSeconds(15))
        .until(
            () ->
                jdbc.sql("SELECT count(*) FROM inbox_processed_events WHERE event_id = :id")
                        .param("id", event)
                        .query(Long.class)
                        .single()
                    == 1);
  }

  private void awaitStatus(UUID event, String expected) {
    await()
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(() -> assertThat(status(event)).isEqualTo(expected));
  }

  private static Request received(Site target, UUID event) {
    return target.received.stream()
        .filter(r -> r.id().equals(PublicId.EVENT.encode(event)))
        .findFirst()
        .orElseThrow();
  }

  private String status(UUID event) {
    return jdbc.sql("SELECT status FROM webhook_deliveries WHERE event_id = :id")
        .param("id", event)
        .query(String.class)
        .optional()
        .orElse(null);
  }

  private long version(UUID delivery) {
    return jdbc.sql("SELECT version FROM webhook_deliveries WHERE id = :id")
        .param("id", delivery)
        .query(Long.class)
        .single();
  }

  private String deliveryId(UUID event) {
    return PublicId.WEBHOOK_DELIVERY.encode(
        jdbc.sql("SELECT id FROM webhook_deliveries WHERE event_id = :id")
            .param("id", event)
            .query(UUID.class)
            .single());
  }

  private List<String> audit(UUID target) {
    return jdbc.sql(
            """
            SELECT concat_ws(' ', actor, action, detail ->> 'previousStatus',
                             detail ->> 'attempts')
            FROM audit_log WHERE target_id = :id ORDER BY occurred_at
            """)
        .param("id", target)
        .query(String.class)
        .list();
  }

  private static String prefix(Merchant owner) {
    return owner.apiKey().substring(0, owner.apiKey().indexOf('.'));
  }

  private <T> T read(MockHttpServletResponse response, String path) throws Exception {
    return JsonPath.read(response.getContentAsString(), path);
  }

  private static void assertProblem(MockHttpServletResponse response, int status, String code)
      throws Exception {
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
    CONTRACT.assertMatches("Problem", response.getContentAsString());
    assertThat(JsonPath.<String>read(response.getContentAsString(), "$.code")).isEqualTo(code);
  }
}
