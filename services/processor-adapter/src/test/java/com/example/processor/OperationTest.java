package com.example.processor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.platform.simulator.ProviderSimulator;
import com.example.platform.test.TestDatabase;
import com.example.platform.test.TestKafka;
import com.example.processor.application.OperationService;
import com.example.processor.application.OperationStore;
import com.example.processor.application.OperationStore.Claimed;
import com.example.processor.domain.model.Operation;
import com.example.processor.domain.model.OperationStatus;
import com.example.processor.domain.port.PaymentProvider;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Runs the whole service against real Kafka, PostgreSQL and the provider simulator over HTTP. */
@SpringBootTest(
    properties = {
      "LOG_FORMAT=",
      "app.consumer.retry.initial-interval=20ms",
      "app.consumer.retry.max-interval=50ms",
      "app.consumer.retry.max-retries=1"
    })
@AutoConfigureObservability
class OperationTest {

  private static final ProviderSimulator PROVIDER = simulator();
  private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private JdbcClient jdbc;
  @Autowired private EventCodec codec;
  @Autowired private OperationService operations;
  @Autowired private OperationStore store;
  @Autowired private PaymentProvider provider;

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "processor_test");
    registry.add("KAFKA_BOOTSTRAP_SERVERS", TestKafka::bootstrapServers);
    registry.add("OUTBOX_POLL_INTERVAL", () -> "50ms");
    registry.add("OPERATIONS_POLL_INTERVAL", () -> "20ms");
    registry.add("OPERATIONS_INITIAL_BACKOFF", () -> "50ms");
    registry.add("OPERATIONS_MAX_SUBMISSIONS", () -> "4");
    registry.add("OPERATIONS_MAX_LOOKUPS", () -> "3");
    registry.add("PROVIDER_URL", PROVIDER::baseUrl);
    registry.add("PROVIDER_READ_TIMEOUT", () -> "400ms");
  }

  // --- Exit criterion: every outcome is reported, and no charge happens twice ---

  @ParameterizedTest
  @CsvSource({
    // token, outcome, code, submissions, executed, passes through UNKNOWN
    "tok_test_visa_approved,        CAPTURED,   APPROVED,             1, true,  false",
    "tok_test_visa_declined,        DECLINED,   INSUFFICIENT_FUNDS,   1, true,  false",
    "tok_test_transient_error,      CAPTURED,   APPROVED,             3, true,  false",
    "tok_test_provider_unavailable, FAILED,     PROVIDER_UNAVAILABLE, 4, false, false",
    "tok_test_response_lost,        CAPTURED,   APPROVED,             1, true,  true",
    "tok_test_request_lost,         CAPTURED,   APPROVED,             2, true,  true",
    "tok_test_unresolvable,         UNRESOLVED, OUTCOME_UNRESOLVED,   1, true,  true",
  })
  void reportsWhatTheProviderDid(
      String token,
      String outcome,
      String code,
      int submissions,
      boolean executed,
      boolean unknownFirst) {
    Operation charge = charge(token);

    send(charge);

    List<EventEnvelope> events = events(charge, unknownFirst ? 2 : 1);
    assertThat(events)
        .extracting(EventEnvelope::eventType)
        .containsExactlyElementsOf(
            unknownFirst
                ? List.of("processor.operation.unknown", "processor.operation.completed")
                : List.of("processor.operation.completed"));
    JsonNode result = codec.data(events.getLast(), JsonNode.class);
    assertThat(result.path("outcome").asText()).isEqualTo(outcome);
    assertThat(result.path("providerResponseCode").asText()).isEqualTo(code);
    assertThat(result.path("paymentId").asText()).isEqualTo(charge.paymentId().toString());
    assertThat(result.path("amountMinor").asLong()).isEqualTo(12_550);
    assertThat(result.path("currency").asText()).isEqualTo("INR");
    assertThat(Instant.parse(result.path("requestedAt").asText()))
        .isBefore(Instant.parse(result.path("completedAt").asText()));
    assertThat(PROVIDER.submissions(charge.idempotencyKey())).isEqualTo(submissions);
    var atProvider = PROVIDER.executed(charge.idempotencyKey());
    assertThat(atProvider != null).isEqualTo(executed);
    if (outcome.equals("CAPTURED")) {
      assertThat(result.path("providerReference").asText()).isEqualTo(atProvider.reference());
    }
  }

  @Test
  void repeatedRequestIsAnsweredAgainButChargedOnce() {
    Operation charge = charge("tok_test_visa_approved");
    send(charge);
    events(charge, 1);

    send(charge); // A new event asking for the same operation.

    List<EventEnvelope> events = events(charge, 2);
    assertThat(events).hasSize(2);
    assertThat(events.get(1).data()).isEqualTo(events.get(0).data());
    assertThat(PROVIDER.submissions(charge.idempotencyKey())).isEqualTo(1);
  }

  @ParameterizedTest
  @CsvSource({
    // token of the refunded charge, outcome, code, submissions
    "tok_test_visa_approved,               REFUNDED,   APPROVED,             1",
    "tok_test_refund_declined,             DECLINED,   REFUND_REFUSED,       1",
    "tok_test_refund_transient_error,      REFUNDED,   APPROVED,             3",
    "tok_test_refund_provider_unavailable, FAILED,     PROVIDER_UNAVAILABLE, 4",
    "tok_test_refund_response_lost,        REFUNDED,   APPROVED,             1",
    "tok_test_refund_request_lost,         REFUNDED,   APPROVED,             2",
    "tok_test_refund_unresolvable,         UNRESOLVED, OUTCOME_UNRESOLVED,   1",
  })
  void refundEndsLikeAChargeDoes(String token, String outcome, String code, int submissions) {
    Operation refund = refund(captured(token), 5_000);
    send(refund);

    boolean unknownFirst =
        List.of("response_lost", "request_lost", "unresolvable").stream().anyMatch(token::endsWith);
    List<EventEnvelope> events = events(refund, unknownFirst ? 2 : 1);

    assertThat(events)
        .allSatisfy(e -> assertThat(e.data().path("operationType").asText()).isEqualTo("REFUND"));
    JsonNode result = codec.data(events.getLast(), JsonNode.class);
    assertThat(result.path("outcome").asText()).isEqualTo(outcome);
    assertThat(result.path("providerResponseCode").asText()).isEqualTo(code);
    assertThat(PROVIDER.submissions(refund.idempotencyKey())).isEqualTo(submissions);
  }

  @Test
  void repeatedRefundRequestRefundsOnce() {
    Operation refund = refund(captured("tok_test_visa_approved"), 10_000);
    send(refund);
    events(refund, 1);

    send(refund);

    assertThat(events(refund, 2)).hasSize(2);
    assertThat(PROVIDER.submissions(refund.idempotencyKey())).isEqualTo(1);
  }

  // --- Resolutions from settlement files ---

  @Test
  void confirmedOutcomeReplacesAnUnresolvedOne() {
    Operation charge = charge("tok_test_unresolvable");
    send(charge);
    events(charge, 2);
    String reference = PROVIDER.executed(charge.idempotencyKey()).reference();

    resolve(charge, "CAPTURED", reference, 12_550);
    resolve(charge, "CAPTURED", reference, 12_550); // Asked twice, answered twice.

    List<EventEnvelope> events = events(charge, 4);
    assertThat(events).hasSize(4);
    JsonNode result = events.get(2).data();
    assertThat(result.path("outcome").asText()).isEqualTo("CAPTURED");
    assertThat(result.path("providerReference").asText()).isEqualTo(reference);
    assertThat(result.path("providerResponseCode").asText()).isEqualTo("CONFIRMED_BY_SETTLEMENT");
    assertThat(events.get(3).data()).isEqualTo(result);
    assertThat(PROVIDER.submissions(charge.idempotencyKey())).isEqualTo(1);
  }

  @Test
  void operationTheProviderNeverExecutedFails() {
    Operation refund = refund(captured("tok_test_refund_unresolvable"), 5_000);
    send(refund);
    events(refund, 2);

    resolve(refund, "FAILED", null, 5_000);

    JsonNode result = events(refund, 3).getLast().data();
    assertThat(result.path("outcome").asText()).isEqualTo("FAILED");
    assertThat(result.path("operationType").asText()).isEqualTo("REFUND");
    assertThat(result.path("providerResponseCode").asText()).isEqualTo("NOT_EXECUTED");
  }

  @ParameterizedTest
  @CsvSource({
    // token, outcome, reference, amount
    "tok_test_unresolvable,  CAPTURED, sim_1, 12551", // another amount
    "tok_test_unresolvable,  REFUNDED, sim_1, 12550", // a refund of a charge
    "tok_test_visa_approved, FAILED,   ,      12550", // known to have succeeded
    "tok_test_visa_declined, CAPTURED, sim_1, 12550", // known to have been declined
  })
  void resolutionThatContradictsTheOperationIsSetAside(
      String token, String outcome, String reference, long amount) {
    Operation charge = charge(token);
    send(charge);
    events(charge, 1);
    await().until(() -> !List.of("UNKNOWN", "IN_FLIGHT").contains(status(charge)));
    String before = status(charge);

    resolve(charge, outcome, reference, amount);

    assertThat(
            TestKafka.read(
                "processor.commands.v1.processor-adapter.operations.dlq",
                1,
                m -> charge.operationId().toString().equals(m.key())))
        .hasSize(1);
    assertThat(status(charge)).isEqualTo(before);
  }

  @Test
  void crashDuringASubmissionDoesNotChargeTwice() {
    Operation charge = charge("tok_test_visa_approved");
    provider.submit(charge); // The provider executed it, and then the worker died.
    insert(charge, OperationStatus.IN_FLIGHT);

    EventEnvelope event = events(charge, 1).getLast();

    assertThat(event.data().path("outcome").asText()).isEqualTo("CAPTURED");
    assertThat(PROVIDER.submissions(charge.idempotencyKey())).isEqualTo(1);
  }

  @Test
  void crashBeforeTheSubmissionStillCharges() {
    Operation charge = charge("tok_test_visa_approved");
    insert(charge, OperationStatus.IN_FLIGHT);

    EventEnvelope event = events(charge, 1).getLast();

    assertThat(event.data().path("outcome").asText()).isEqualTo("CAPTURED");
    assertThat(PROVIDER.submissions(charge.idempotencyKey())).isEqualTo(1);
  }

  @Test
  void workerThatLostItsClaimCannotRecordAResult() {
    Operation charge = charge("tok_test_visa_approved");
    send(charge);
    events(charge, 1);
    var stale =
        new Claimed(
            charge, OperationStatus.UNKNOWN, 3, 0, true, "corr-123", null, UUID.randomUUID());

    operations.execute(stale);
    assertThat(store.finish(stale, OperationStatus.FAILED, null, "PROVIDER_UNAVAILABLE")).isEmpty();
    assertThat(store.retryLater(stale, OperationStatus.UNKNOWN, Duration.ZERO)).isFalse();

    assertThat(status(charge)).isEqualTo("CAPTURED");
    assertThat(events(charge, 1)).hasSize(1);
  }

  @Test
  void concurrentWorkersNeverShareAnOperation() throws Exception {
    List<Operation> charges =
        IntStream.range(0, 40).mapToObj(i -> charge("tok_test_visa_approved")).toList();
    charges.forEach(charge -> insert(charge, OperationStatus.REQUESTED));

    // Four workers here compete with the service's own.
    Callable<Void> worker =
        () -> {
          for (var claimed = operations.claim(5); !claimed.isEmpty(); ) {
            claimed.forEach(operations::execute);
            claimed = operations.claim(5);
          }
          return null;
        };
    try (var executor = Executors.newFixedThreadPool(4)) {
      for (var done : executor.invokeAll(List.of(worker, worker, worker, worker))) {
        done.get();
      }
    }

    for (Operation charge : charges) {
      await().atMost(Duration.ofSeconds(10)).until(() -> "CAPTURED".equals(status(charge)));
      assertThat(PROVIDER.submissions(charge.idempotencyKey())).isEqualTo(1);
    }
  }

  @Test
  void unknownCommandIsSetAsideInsteadOfSkipped() {
    Operation charge = charge("tok_test_visa_approved");

    send(charge, "processor.operation.reversed");

    assertThat(
            TestKafka.read(
                "processor.commands.v1.processor-adapter.operations.dlq",
                1,
                m -> charge.operationId().toString().equals(m.key())))
        .hasSize(1);
    assertThat(status(charge)).isEqualTo("missing");
  }

  @Test
  void resultKeepsTheCorrelationAndTraceOfTheRequest() {
    Operation charge = charge("tok_test_response_lost");

    send(charge);

    assertThat(events(charge, 2))
        .allSatisfy(
            event -> {
              assertThat(event.correlationId()).isEqualTo("corr-123");
              assertThat(event.traceparent()).contains(TRACE_ID);
            });
  }

  // --- Helpers ---

  private static ProviderSimulator simulator() {
    try {
      var journal = Files.createTempDirectory("provider").resolve("charges.jsonl");
      return new ProviderSimulator(0, journal, Duration.ofSeconds(1));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Operation charge(String token) {
    return new Operation(
        UUID.randomUUID(), UUID.randomUUID(), Operation.Type.CHARGE, 12_550, "INR", token, null);
  }

  /** A charge that the provider has captured. Returns its reference. */
  private String captured(String token) {
    Operation charge = charge(token);
    return ((PaymentProvider.Executed) provider.submit(charge)).reference();
  }

  private static Operation refund(String chargeReference, long amount) {
    return new Operation(
        UUID.randomUUID(),
        UUID.randomUUID(),
        Operation.Type.REFUND,
        amount,
        "INR",
        null,
        chargeReference);
  }

  /** Sends the published example with its own IDs, so these tests follow the contract. */
  private void send(Operation charge) {
    send(charge, "processor.operation.requested");
  }

  private void send(Operation charge, String type) {
    String event;
    try (var in =
        OperationTest.class.getResourceAsStream(
            "/contracts/events/examples/processor.operation.requested.v1.json")) {
      event =
          new String(in.readAllBytes(), StandardCharsets.UTF_8)
              .replaceAll("7fda7b91-0e8f-4c0a-b71b-6f9e30d6f114", UUID.randomUUID().toString())
              .replace("c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80", charge.operationId().toString())
              .replace("f91a8e00-7d16-4c93-a4f4-13ec5d13a202", charge.paymentId().toString())
              .replace(
                  "\"paymentMethodToken\": \"tok_test_visa_approved\"",
                  charge.paymentMethodToken() != null
                      ? "\"paymentMethodToken\": \"" + charge.paymentMethodToken() + "\""
                      : "\"chargeReference\": \"" + charge.chargeReference() + "\"")
              .replace("CHARGE", charge.operationType().name())
              .replace("12550", Long.toString(charge.amountMinor()))
              .replace("processor.operation.requested", type);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    var message =
        new ProducerRecord<>("processor.commands.v1", charge.operationId().toString(), event);
    message
        .headers()
        .add(
            "traceparent",
            ("00-" + TRACE_ID + "-00f067aa0ba902b7-01").getBytes(StandardCharsets.UTF_8));
    kafka.send(message).join();
  }

  private void resolve(Operation operation, String outcome, String reference, long amount) {
    try (var in =
        OperationTest.class.getResourceAsStream(
            "/contracts/events/examples/processor.resolution.requested.v1.json")) {
      String event =
          new String(in.readAllBytes(), StandardCharsets.UTF_8)
              .replace("7fda7b91-0e8f-4c0a-b71b-6f9e30d6f121", UUID.randomUUID().toString())
              .replace("c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80", operation.operationId().toString())
              .replace("f91a8e00-7d16-4c93-a4f4-13ec5d13a202", operation.paymentId().toString())
              .replace("CAPTURED", outcome)
              .replace("\"sim_123\"", reference == null ? "null" : "\"" + reference + "\"")
              .replace("12550", Long.toString(amount));
      kafka.send("processor.commands.v1", operation.operationId().toString(), event).join();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** An overdue operation, as a worker would find it. */
  private void insert(Operation charge, OperationStatus status) {
    jdbc.sql(
            """
            INSERT INTO provider_operations (id, internal_operation_id, payment_id,
                operation_type, amount_minor, currency, payment_method_token_ref, provider_name,
                provider_idempotency_key, status, attempts, version, next_attempt_at,
                correlation_id, requested_by_event)
            VALUES (:id, :id, :payment, 'CHARGE', :amount, 'INR', :token, 'simulator', :key,
                :status, 0, 0, now() - interval '1 second', 'corr-123', :id)
            """)
        .param("id", charge.operationId())
        .param("payment", charge.paymentId())
        .param("amount", charge.amountMinor())
        .param("token", charge.paymentMethodToken())
        .param("key", charge.idempotencyKey())
        .param("status", status.name())
        .update();
  }

  private String status(Operation charge) {
    return jdbc.sql("SELECT status FROM provider_operations WHERE internal_operation_id = :id")
        .param("id", charge.operationId())
        .query(String.class)
        .optional()
        .orElse("missing");
  }

  private List<EventEnvelope> events(Operation charge, int expected) {
    return TestKafka.read(
            "processor.events.v1", expected, m -> charge.operationId().toString().equals(m.key()))
        .stream()
        .map(m -> codec.read(m.value()))
        .toList();
  }
}
