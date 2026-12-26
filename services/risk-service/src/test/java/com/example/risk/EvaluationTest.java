package com.example.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.platform.kernel.CorrelationId;
import com.example.platform.kernel.PublicId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.platform.test.OpenApiContract;
import com.example.platform.test.TestDatabase;
import com.example.platform.test.TestKafka;
import com.example.risk.application.EvaluationService;
import com.example.risk.domain.model.PaymentToAssess;
import com.example.risk.domain.port.PaymentHistory;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.tracing.Tracer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "LOG_FORMAT=",
      "management.server.port=",
      "app.consumer.retry.initial-interval=50ms",
      "app.consumer.retry.max-interval=100ms",
      "app.consumer.retry.max-retries=2"
    })
@AutoConfigureObservability
@AutoConfigureMockMvc
class EvaluationTest {

  private static final OpenApiContract CONTRACT = OpenApiContract.load("risk-service.v1.yaml");
  private static final String TOPIC = "risk.commands.v1";
  private static final String GROUP = "risk-service.evaluation";
  private static final String DEAD_LETTERS = TOPIC + "." + GROUP + ".dlq";
  private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private KafkaListenerEndpointRegistry listeners;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transactions;
  @Autowired private Tracer tracer;
  @Autowired private MockMvc mvc;
  @Autowired private EventCodec codec;
  @Autowired private EvaluationService evaluations;
  @MockitoSpyBean private PaymentHistory history;

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "risk_test");
    registry.add("KAFKA_BOOTSTRAP_SERVERS", TestKafka::bootstrapServers);
    registry.add("OUTBOX_POLL_INTERVAL", () -> "50ms");
    registry.add("RISK_ANALYST_PASSWORD", () -> "test-only-password");
  }

  @Test
  void countsPaymentsPerMerchantAndMinute() {
    UUID merchant = UUID.randomUUID();
    send(event(UUID.randomUUID(), merchant, "2026-12-24T12:00:01Z"));
    send(event(UUID.randomUUID(), merchant, "2026-12-24T12:00:59Z"));
    send(event(UUID.randomUUID(), merchant, "2026-12-24T12:01:00Z"));

    awaitCount(merchant, 3);

    assertThat(
            jdbc.sql(
                    """
                    SELECT to_char(bucket_start AT TIME ZONE 'UTC', 'HH24:MI') || ' ' ||
                           payment_count || ' ' || amount_minor
                    FROM merchant_velocity_buckets WHERE merchant_id = :id ORDER BY bucket_start
                    """)
                .param("id", merchant)
                .query(String.class)
                .list())
        .containsExactly("12:00 2 25100", "12:01 1 12550");
  }

  // --- Decisions ---

  @ParameterizedTest
  @CsvSource({
    // amount, token, decision, reasons
    "4999999,  tok_test_visa_approved, APPROVE, ''",
    "5000000,  tok_test_visa_approved, REVIEW,  HIGH_AMOUNT",
    "50000000, tok_test_visa_approved, DECLINE, HIGH_AMOUNT",
    "12550,    tok_test_blocked,       DECLINE, BLOCKED_INSTRUMENT",
    "5000000,  tok_test_blocked,       DECLINE, BLOCKED_INSTRUMENT HIGH_AMOUNT",
  })
  void answersWithTheDecisionOfTheActiveRules(
      long amount, String token, String decision, String reasons) {
    UUID payment = UUID.randomUUID();
    send(
        request(payment, UUID.randomUUID())
            .replace("12550", Long.toString(amount))
            .replace("tok_test_visa_approved", token));

    EventEnvelope answer = answers(payment, 1).getFirst();

    var data = codec.data(answer, JsonNode.class);
    assertThat(answer.eventType()).isEqualTo("risk.evaluation.completed");
    assertThat(data.path("decision").asText()).isEqualTo(decision);
    assertThat(data.path("reasonCodes"))
        .extracting(JsonNode::asText)
        .containsExactly(reasons.isEmpty() ? new String[0] : reasons.split(" "));
    assertThat(data.path("ruleSetVersion").asText()).isEqualTo("2026-12");
  }

  @Test
  void askingAgainRepeatsTheAnswerWithoutCountingTwice() throws Exception {
    UUID payment = UUID.randomUUID();
    UUID merchant = UUID.randomUUID();
    send(request(payment, merchant));
    answers(payment, 1);
    setLevel(merchant, "BLOCKED"); // Would change the answer if it were worked out again.

    send(request(payment, merchant));

    var answers = answers(payment, 2);
    assertThat(answers).hasSize(2);
    assertThat(answers.get(1).data()).isEqualTo(answers.get(0).data());
    assertThat(count(merchant)).isEqualTo(1);
  }

  @Test
  void simultaneousAttemptsCannotSlipPastTheLimit() throws Exception {
    UUID merchant = UUID.randomUUID();
    List<UUID> payments = Stream.generate(UUID::randomUUID).limit(12).toList();
    Instant at = Instant.parse("2026-12-24T12:00:42Z");
    List<Callable<Void>> attempts =
        payments.stream()
            .<Callable<Void>>map(
                id ->
                    () -> {
                      CorrelationId.runWith(
                          "corr-burst",
                          () ->
                              evaluations.evaluate(
                                  UUID.randomUUID(),
                                  new PaymentToAssess(
                                      id, merchant, 100, "INR", "tok_test_visa_approved", at)));
                      return null;
                    })
            .toList();
    try (var executor = Executors.newFixedThreadPool(4)) {
      for (var done : executor.invokeAll(attempts)) {
        done.get();
      }
    }

    assertThat(
            jdbc.sql(
                    """
                    SELECT decision || ' ' || count(*) FROM risk_decisions
                    WHERE merchant_id = :id GROUP BY decision ORDER BY decision
                    """)
                .param("id", merchant)
                .query(String.class)
                .list())
        .containsExactly("APPROVE 4", "REVIEW 8");
  }

  // --- Reviews ---

  @Test
  void analystSettlesAHeldPaymentOnce() throws Exception {
    UUID payment = UUID.randomUUID();
    UUID merchant = UUID.randomUUID();
    setLevel(merchant, "HIGH");
    send(request(payment, merchant));
    answers(payment, 1);
    String publicId = PublicId.PAYMENT.encode(payment);
    var held = asAnalyst(get("/api/v1/risk/reviews?limit=200")).getContentAsString();
    CONTRACT.assertMatches("HeldPayments", held);
    assertThat(held).contains(publicId).doesNotContain("tok_test");

    var approved = review(payment, "APPROVE");
    CONTRACT.assertMatches("Review", approved.getContentAsString());
    assertThat(review(payment, "APPROVE").getContentAsString())
        .isEqualTo(approved.getContentAsString());
    var contradicting = review(payment, "DECLINE");
    assertThat(contradicting.getStatus()).isEqualTo(409);
    CONTRACT.assertMatches("Problem", contradicting.getContentAsString());

    var answers = answers(payment, 2);
    assertThat(answers)
        .extracting(EventEnvelope::eventType)
        .containsExactly("risk.evaluation.completed", "risk.review.completed");
    assertThat(answers.getLast().data().path("decision").asText()).isEqualTo("APPROVE");
    assertThat(asAnalyst(get("/api/v1/risk/reviews?limit=200")).getContentAsString())
        .doesNotContain(publicId);

    send(request(payment, merchant)); // If the review got lost, asking again brings it back.
    assertThat(answers(payment, 4))
        .extracting(EventEnvelope::eventType)
        .endsWith("risk.evaluation.completed", "risk.review.completed");
  }

  @Test
  void onlyHeldPaymentsCanBeReviewed() throws Exception {
    UUID payment = UUID.randomUUID();
    send(request(payment, UUID.randomUUID()));
    answers(payment, 1);

    assertThat(review(payment, "APPROVE").getStatus()).isEqualTo(404);
    assertThat(review(UUID.randomUUID(), "APPROVE").getStatus()).isEqualTo(404);
  }

  @Test
  void apiIsForAnalystsOnly() throws Exception {
    var anonymous = mvc.perform(get("/api/v1/risk/reviews")).andReturn().getResponse();
    var wrong =
        mvc.perform(get("/api/v1/risk/reviews").with(httpBasic("risk-analyst", "guess")))
            .andReturn()
            .getResponse();

    assertThat(anonymous.getStatus()).isEqualTo(401);
    assertThat(wrong.getStatus()).isEqualTo(401);
  }

  @ParameterizedTest
  @ValueSource(strings = {"risk_rules", "risk_decisions", "merchant_risk_levels"})
  void recordsCannotBeRewritten(String table) throws Exception {
    UUID merchant = UUID.randomUUID();
    setLevel(merchant, "HIGH");
    UUID payment = UUID.randomUUID();
    send(request(payment, merchant));
    answers(payment, 1);

    assertThatThrownBy(() -> jdbc.sql("DELETE FROM " + table).update())
        .hasMessageContaining("append-only");
  }

  // --- Duplicates are harmless ---

  @Test
  void duplicateEventIsCountedOnce() {
    UUID merchant = UUID.randomUUID();
    String event = event(UUID.randomUUID(), merchant);
    send(event);
    send(event);
    // Same partition, so once this is counted the duplicate has been handled.
    send(event(UUID.randomUUID(), merchant));

    awaitCount(merchant, 2);
    settle();
    assertThat(count(merchant)).isEqualTo(2);
  }

  @Test
  void redeliveryAfterACrashBeforeTheOffsetCommitChangesNothing() {
    UUID merchant = UUID.randomUUID();
    RecordMetadata first = send(event(UUID.randomUUID(), merchant));
    send(event(UUID.randomUUID(), merchant));
    awaitCount(merchant, 2);

    // Put the group's position back, as if it had died after the database commit.
    var container = listeners.getListenerContainer(GROUP);
    container.stop();
    var partition = new TopicPartition(TOPIC, first.partition());
    try (Admin admin = admin()) {
      await()
          .atMost(Duration.ofSeconds(20))
          .ignoreExceptions()
          .until(
              () -> {
                admin
                    .alterConsumerGroupOffsets(
                        GROUP, Map.of(partition, new OffsetAndMetadata(first.offset())))
                    .all()
                    .get();
                return true;
              });
    }
    container.start();
    RecordMetadata last = send(event(UUID.randomUUID(), merchant));

    awaitCount(merchant, 3);
    awaitCommitted(last);
    assertThat(count(merchant)).isEqualTo(3);
  }

  // --- Exit criterion: the offset moves only after durable processing ---

  @Test
  void offsetIsCommittedOnlyAfterTheDatabaseCommit() {
    UUID merchant = UUID.randomUUID();
    var sent = new AtomicReference<RecordMetadata>();

    transactions.executeWithoutResult(
        status -> {
          // Blocks the consumer inside its own transaction.
          jdbc.sql("LOCK TABLE merchant_velocity_buckets IN EXCLUSIVE MODE").update();
          sent.set(send(event(UUID.randomUUID(), merchant)));
          await()
              .atMost(Duration.ofSeconds(10))
              .until(
                  () ->
                      jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted")
                              .query(Long.class)
                              .single()
                          > 0);
          assertThat(committedOffset(sent.get())).isLessThanOrEqualTo(sent.get().offset());
        });

    awaitCount(merchant, 1);
    awaitCommitted(sent.get());
  }

  // --- Retries and dead letters ---

  @Test
  void databaseOutageIsWaitedOutHoweverLongItLasts() {
    UUID merchant = UUID.randomUUID();
    var failures = new AtomicInteger();
    doAnswer(
            call -> {
              if (failures.incrementAndGet() <= 6) { // Three times the limit for other errors.
                throw new CannotGetJdbcConnectionException("simulated outage");
              }
              return call.callRealMethod();
            })
        .when(history)
        .count(paymentOf(merchant));
    UUID eventId = UUID.randomUUID();

    send(event(eventId, merchant));

    awaitCount(merchant, 1);
    assertThat(failures).hasValue(7);
    assertThat(deadLetters(0, eventId.toString())).isEmpty();
  }

  @Test
  void unexpectedFailureIsRetriedThenDeadLetteredAndTheNextMessageProceeds() {
    UUID broken = UUID.randomUUID();
    UUID healthy = UUID.randomUUID();
    var attempts = new AtomicInteger();
    doAnswer(
            call -> {
              attempts.incrementAndGet();
              throw new IllegalStateException("secret detail 4111111111111111");
            })
        .when(history)
        .count(paymentOf(broken));
    UUID eventId = UUID.randomUUID();

    RecordMetadata sent = send("same-key", event(eventId, broken));
    send("same-key", event(UUID.randomUUID(), healthy));

    awaitCount(healthy, 1);
    assertThat(attempts).as("one attempt and two retries").hasValue(3);
    assertThat(count(broken)).isZero();
    var letter = deadLetters(1, eventId.toString()).getFirst();
    assertThat(header(letter, "x-event-id")).isEqualTo(eventId.toString());
    assertThat(header(letter, "x-error-category")).isEqualTo("RETRIES_EXHAUSTED");
    assertThat(header(letter, "x-error-detail")).isEqualTo("java.lang.IllegalStateException");
    assertThat(Instant.parse(header(letter, "x-first-failed-at")))
        .isBefore(Instant.parse(header(letter, "x-last-failed-at")));
    assertThat(header(letter, KafkaHeaders.DLT_ORIGINAL_TOPIC)).isEqualTo(TOPIC);
    assertThat(bytes(letter, KafkaHeaders.DLT_ORIGINAL_PARTITION).getInt())
        .isEqualTo(sent.partition());
    assertThat(bytes(letter, KafkaHeaders.DLT_ORIGINAL_OFFSET).getLong()).isEqualTo(sent.offset());
    letter
        .headers()
        .forEach(
            h ->
                assertThat(new String(h.value(), StandardCharsets.UTF_8))
                    .as(h.key())
                    .doesNotContain("4111111111111111"));
  }

  @Test
  void eventBreakingItsContractIsDeadLetteredWithoutRetry() {
    UUID merchant = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    String marker = "not json " + eventId;
    send("same-key", event(eventId, merchant).replace("12550", "-1"));
    send("same-key", marker);
    send("same-key", event(UUID.randomUUID(), merchant));

    awaitCount(merchant, 1);

    var letters = deadLetters(2, eventId.toString());
    assertThat(letters)
        .extracting(m -> header(m, "x-error-category"))
        .containsExactly("INVALID_EVENT", "INVALID_EVENT");
    assertThat(letters)
        .extracting(m -> header(m, "x-event-id"))
        .containsExactly(eventId.toString(), "unknown");
    assertThat(header(letters.getFirst(), "x-error-detail")).contains("amountMinor");
  }

  @Test
  void otherEventTypesAreSkipped() {
    UUID merchant = UUID.randomUUID();
    UUID eventId = UUID.randomUUID();
    send(event(eventId, merchant).replace("evaluation.requested", "evaluation.archived"));
    send(event(UUID.randomUUID(), merchant));

    awaitCount(merchant, 1);
    assertThat(deadLetters(0, eventId.toString())).isEmpty();
  }

  // --- Observability ---

  @Test
  void processingContinuesTheCorrelationAndTrace() {
    UUID merchant = UUID.randomUUID();
    var seen = new AtomicReference<String>();
    doAnswer(
            call -> {
              seen.set(CorrelationId.current() + " " + tracer.currentSpan().context().traceId());
              return call.callRealMethod();
            })
        .when(history)
        .count(paymentOf(merchant));

    var message = new ProducerRecord<>(TOPIC, "k", event(UUID.randomUUID(), merchant));
    message
        .headers()
        .add(
            "traceparent",
            ("00-" + TRACE_ID + "-00f067aa0ba902b7-01").getBytes(StandardCharsets.UTF_8));
    kafka.send(message).join();

    awaitCount(merchant, 1);
    assertThat(seen).hasValue("corr-123 " + TRACE_ID);
  }

  // --- Helpers ---

  private RecordMetadata send(String event) {
    return send("same-key", event);
  }

  private RecordMetadata send(String key, String event) {
    return kafka.send(TOPIC, key, event).join().getRecordMetadata();
  }

  /** The published example with its own IDs, so these tests follow the contract. */
  private static String event(UUID eventId, UUID merchant) {
    return event(eventId, merchant, "2026-12-24T12:00:42Z");
  }

  private static String event(UUID eventId, UUID merchant, String requestedAt) {
    return event(eventId, UUID.randomUUID(), merchant, requestedAt);
  }

  private static String event(UUID eventId, UUID payment, UUID merchant, String requestedAt) {
    try (var in =
        EvaluationTest.class.getResourceAsStream(
            "/contracts/events/examples/risk.evaluation.requested.v1.json")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .replace("7fda7b91-0e8f-4c0a-b71b-6f9e30d6f111", eventId.toString())
          .replace("f91a8e00-7d16-4c93-a4f4-13ec5d13a202", payment.toString())
          .replace("2e5c1f0a-93b7-4d0e-8a55-0d7c6f1b9e34", merchant.toString())
          .replace("2026-12-24T12:00:42Z", requestedAt);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static String request(UUID payment, UUID merchant) {
    return event(UUID.randomUUID(), payment, merchant, "2026-12-24T12:00:42Z");
  }

  private List<EventEnvelope> answers(UUID payment, int expected) {
    return TestKafka.read("risk.events.v1", expected, m -> payment.toString().equals(m.key()))
        .stream()
        .map(m -> codec.read(m.value()))
        .toList();
  }

  private MockHttpServletResponse review(UUID payment, String decision) throws Exception {
    return asAnalyst(
        put("/api/v1/risk/reviews/" + PublicId.PAYMENT.encode(payment))
            .content("{\"decision\":\"" + decision + "\",\"note\":\"Called the merchant\"}"));
  }

  private void setLevel(UUID merchant, String level) throws Exception {
    var response =
        asAnalyst(
            put("/api/v1/risk/merchants/" + PublicId.MERCHANT.encode(merchant) + "/level")
                .content("{\"level\":\"" + level + "\",\"note\":\"Chargebacks\"}"));
    assertThat(response.getStatus()).isEqualTo(204);
  }

  private MockHttpServletResponse asAnalyst(MockHttpServletRequestBuilder request)
      throws Exception {
    return mvc.perform(
            request
                .with(httpBasic("risk-analyst", "test-only-password"))
                .contentType(MediaType.APPLICATION_JSON))
        .andReturn()
        .getResponse();
  }

  private static PaymentToAssess paymentOf(UUID merchant) {
    return argThat(p -> p != null && p.merchantId().equals(merchant));
  }

  private long count(UUID merchant) {
    return jdbc.sql(
            """
            SELECT coalesce(sum(payment_count), 0) FROM merchant_velocity_buckets
            WHERE merchant_id = :id
            """)
        .param("id", merchant)
        .query(Long.class)
        .single();
  }

  private void awaitCount(UUID merchant, long expected) {
    await().atMost(Duration.ofSeconds(20)).until(() -> count(merchant) >= expected);
  }

  private void settle() {
    awaitCommitted(send(event(UUID.randomUUID(), UUID.randomUUID())));
  }

  private void awaitCommitted(RecordMetadata message) {
    await().atMost(Duration.ofSeconds(20)).until(() -> committedOffset(message) > message.offset());
  }

  private static long committedOffset(RecordMetadata message) {
    try (Admin admin = admin()) {
      var offsets =
          admin
              .listConsumerGroupOffsets(GROUP)
              .partitionsToOffsetAndMetadata()
              .toCompletionStage()
              .toCompletableFuture()
              .join();
      var offset = offsets.get(new TopicPartition(message.topic(), message.partition()));
      return offset == null ? 0 : offset.offset();
    }
  }

  private static Admin admin() {
    return Admin.create(Map.of("bootstrap.servers", TestKafka.bootstrapServers()));
  }

  private static List<ConsumerRecord<String, String>> deadLetters(int expected, String text) {
    return TestKafka.read(DEAD_LETTERS, expected, m -> m.value().contains(text));
  }

  private static String header(ConsumerRecord<?, ?> message, String name) {
    return new String(message.headers().lastHeader(name).value(), StandardCharsets.UTF_8);
  }

  private static ByteBuffer bytes(ConsumerRecord<?, ?> message, String name) {
    return ByteBuffer.wrap(message.headers().lastHeader(name).value());
  }
}
