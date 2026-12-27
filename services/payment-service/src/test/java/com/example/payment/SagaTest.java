package com.example.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.payment.application.PaymentSagaService;
import com.example.platform.kernel.PublicId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.platform.test.MerchantServiceStub;
import com.example.platform.test.MerchantServiceStub.Merchant;
import com.example.platform.test.OpenApiContract;
import com.example.platform.test.TestDatabase;
import com.example.platform.test.TestKafka;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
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
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** The test plays Risk Service and Processor Adapter, using their published examples. */
@SpringBootTest(
    properties = {
      "management.server.port=",
      "LOG_FORMAT=",
      "app.consumer.retry.initial-interval=20ms",
      "app.consumer.retry.max-interval=50ms",
      "app.consumer.retry.max-retries=1"
    })
@AutoConfigureMockMvc
@AutoConfigureObservability
@DirtiesContext // Its listener must not outlive it and take answers meant for SagaRestartTest.
class SagaTest {

  private static final MerchantServiceStub MERCHANTS = new MerchantServiceStub();
  private static final OpenApiContract CONTRACT = OpenApiContract.load("payment-service.v1.yaml");
  private static final String RISK = "risk.events.v1";
  private static final String PROCESSOR = "processor.events.v1";
  private static final String LEDGER = "ledger.events.v1";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private EventCodec codec;
  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private PaymentSagaService saga;

  private final Set<UUID> sent = new HashSet<>();
  private final Merchant merchant = MERCHANTS.merchant(1_000_000, 10_000_000);

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "payment_saga_test");
    registry.add("MERCHANT_SERVICE_URL", MERCHANTS::baseUrl);
    registry.add("PAYMENT_SERVICE_PASSWORD", () -> "test-only-password");
    registry.add("KAFKA_BOOTSTRAP_SERVERS", TestKafka::bootstrapServers);
    registry.add("OUTBOX_POLL_INTERVAL", () -> "50ms");
    registry.add("SAGA_POLL_INTERVAL", () -> "1h"); // Tests ask again themselves.
  }

  // --- Exit criterion: every path works ---

  @Test
  void approvedPaymentIsCaptured() throws Exception {
    UUID payment = create();
    EventEnvelope request = commands("risk.commands.v1", payment, 1).getFirst();
    assertThat(request.data().path("merchantId").asText()).isEqualTo(merchant.id().toString());

    UUID operation = approve(payment);
    awaitStatus(payment, "PENDING_PROCESSOR");
    completed(payment, operation, "CAPTURED", "APPROVED");

    awaitStatus(payment, "CAPTURED");
    assertThat(history(payment))
        .containsExactly("CREATED", "VALIDATING", "PENDING_RISK", "PENDING_PROCESSOR", "CAPTURED");
    assertThat(column(payment, "provider_reference")).isEqualTo("sim_123");
    assertThat(dailyUsage()).isEqualTo(100);
    assertThat(step(payment)).isEqualTo("LEDGER_POSTING");
    var posting = commands("ledger.commands.v1", operation, 1).getFirst().data();
    assertThat(posting.path("paymentId").asText()).isEqualTo(payment.toString());
    assertThat(posting.path("merchantId").asText()).isEqualTo(merchant.id().toString());
    assertThat(posting.path("amountMinor").asLong()).isEqualTo(100);

    posted(payment, operation);
    settle();
    assertThat(step(payment)).isEqualTo("DONE");
    assertThat(status(payment)).isEqualTo("CAPTURED");
  }

  @Test
  void ledgerIsAskedAgainUntilItConfirms() throws Exception {
    UUID payment = create();
    UUID operation = approve(payment);
    completed(payment, operation, "CAPTURED", "APPROVED");
    awaitStatus(payment, "CAPTURED");

    makeOverdue(payment);
    saga.askAgain(payment);

    var requests = commands("ledger.commands.v1", operation, 2);
    assertThat(requests).hasSize(2);
    assertThat(requests.get(1).data()).isEqualTo(requests.get(0).data());
    assertThat(status(payment)).as("a slow ledger does not hold it up").isEqualTo("CAPTURED");
    posted(payment, operation);
    posted(payment, operation);
    settle();
    assertThat(step(payment)).isEqualTo("DONE");
  }

  @Test
  void riskDeclineEndsThePaymentWithoutAskingTheProvider() throws Exception {
    UUID payment = create();

    evaluated(payment, "DECLINE");

    awaitStatus(payment, "DECLINED");
    assertThat(failureCode(payment)).isEqualTo("RISK_DECLINED");
    assertThat(dailyUsage()).as("declined money does not count").isZero();
    assertThat(operation(payment)).isNull();
  }

  @ParameterizedTest
  @CsvSource({"APPROVE,PENDING_PROCESSOR", "DECLINE,DECLINED"})
  void heldPaymentFollowsTheAnalyst(String decision, String status) throws Exception {
    UUID payment = create();
    evaluated(payment, "REVIEW");
    awaitStatus(payment, "PENDING_REVIEW");
    assertThat(operation(payment)).isNull();

    send(RISK, payment, example("risk.review.completed", payment).replace("APPROVE", decision));

    awaitStatus(payment, status);
  }

  @Test
  void heldPaymentCanBeCancelledAndALaterApprovalChangesNothing() throws Exception {
    UUID payment = create();
    evaluated(payment, "REVIEW");
    awaitStatus(payment, "PENDING_REVIEW");
    assertThat(cancel(payment).getStatus()).isEqualTo(200);

    send(RISK, payment, example("risk.review.completed", payment));
    settle();

    assertThat(status(payment)).isEqualTo("CANCELLED");
    assertThat(operation(payment)).isNull();
  }

  @ParameterizedTest
  @CsvSource({"DECLINED,INSUFFICIENT_FUNDS", "FAILED,PROVIDER_UNAVAILABLE"})
  void unsuccessfulChargeDeclinesThePayment(String outcome, String code) throws Exception {
    UUID payment = create();
    UUID operation = approve(payment);

    completed(payment, operation, outcome, code);

    awaitStatus(payment, "DECLINED");
    assertThat(failureCode(payment)).isEqualTo(code);
    assertThat(dailyUsage()).isZero();
  }

  @ParameterizedTest
  @CsvSource({
    "CAPTURED,CAPTURED,100",
    "DECLINED,DECLINED,0",
    "UNRESOLVED,FAILED_REQUIRES_REVIEW,100"
  })
  void unknownOutcomeStaysOpenUntilItIsResolved(String outcome, String status, long usage)
      throws Exception {
    UUID payment = create();
    UUID operation = approve(payment);
    send(PROCESSOR, operation, example("processor.operation.unknown", payment, operation));
    awaitStatus(payment, "PROCESSING_UNKNOWN");
    assertThat(cancel(payment).getStatus()).as("money may have moved").isEqualTo(409);

    completed(payment, operation, outcome, "SOME_CODE");

    awaitStatus(payment, status);
    assertThat(dailyUsage()).isEqualTo(usage);
    assertThat(commands("processor.commands.v1", operation, 1)).hasSize(1);
  }

  /** Reconciliation finds the answer days after everybody stopped asking. */
  @ParameterizedTest
  @CsvSource({"CAPTURED,CAPTURED,100,1", "FAILED,DECLINED,0,0"})
  void paymentInReviewAcceptsALateOutcome(String outcome, String status, long usage, int postings)
      throws Exception {
    UUID payment = create();
    UUID operation = approve(payment);
    completed(payment, operation, "UNRESOLVED", "LOOKUPS_EXHAUSTED");
    awaitStatus(payment, "FAILED_REQUIRES_REVIEW");

    completed(payment, operation, outcome, "SOME_CODE");

    awaitStatus(payment, status);
    assertThat(dailyUsage()).isEqualTo(usage);
    assertThat(commands("processor.commands.v1", operation, 1)).hasSize(1);
    assertThat(commands("ledger.commands.v1", operation, postings)).hasSize(postings);
  }

  @Test
  void refundPassesThroughTheProviderAndTheLedger() throws Exception {
    UUID payment = create();
    UUID operation = approve(payment);
    completed(payment, operation, "CAPTURED", "APPROVED");
    awaitStatus(payment, "CAPTURED");
    UUID refund = refund(payment);
    var command = commands("processor.commands.v1", refund, 1).getFirst().data();
    assertThat(command.path("operationType").asText()).isEqualTo("REFUND");
    assertThat(command.path("chargeReference").asText()).isEqualTo("sim_123");
    assertThat(command.has("paymentMethodToken")).isFalse();

    send(
        PROCESSOR,
        refund,
        ofRefund(example("processor.operation.unknown", payment, refund), "operationType"));
    awaitRefund(refund, "PROCESSING_UNKNOWN");
    send(
        PROCESSOR,
        refund,
        ofRefund(example("processor.operation.completed", payment, refund), "operationType")
            .replace("CAPTURED", "REFUNDED"));
    awaitRefund(refund, "SUCCEEDED");
    var posting = commands("ledger.commands.v1", refund, 1).getFirst().data();
    assertThat(posting.path("postingType").asText()).isEqualTo("REFUND");
    send(
        LEDGER,
        refund,
        ofRefund(example("ledger.posting.completed", payment, refund), "postingType"));
    settle();

    assertThat(status(payment)).as("the payment itself is untouched").isEqualTo("CAPTURED");
    assertThat(
            jdbc.sql("SELECT count(*) FROM refunds WHERE id = :id AND next_request_at IS NULL")
                .param("id", refund)
                .query(Long.class)
                .single())
        .as("nothing left to ask")
        .isEqualTo(1);
    var news = commands("refund.events.v1", refund, 1).getFirst().data();
    assertThat(news.path("status").asText()).isEqualTo("SUCCEEDED");
  }

  @Test
  void outcomesThatMerchantsActOnArePublished() throws Exception {
    UUID captured = create();
    completed(captured, approve(captured), "CAPTURED", "APPROVED");
    UUID declinedByRisk = create();
    evaluated(declinedByRisk, "DECLINE");
    UUID declined = create();
    completed(declined, approve(declined), "DECLINED", "INSUFFICIENT_FUNDS");
    UUID unresolved = create();
    completed(unresolved, approve(unresolved), "UNRESOLVED", "OUTCOME_UNRESOLVED");
    UUID cancelled = create();
    evaluated(cancelled, "REVIEW");
    awaitStatus(cancelled, "PENDING_REVIEW");
    cancel(cancelled);

    assertThat(published(captured)).isEqualTo("CAPTURED null");
    assertThat(published(declinedByRisk)).isEqualTo("DECLINED RISK_DECLINED");
    assertThat(published(declined)).isEqualTo("DECLINED INSUFFICIENT_FUNDS");
    assertThat(published(unresolved)).startsWith("FAILED_REQUIRES_REVIEW");
    assertThat(published(cancelled)).startsWith("CANCELLED");
  }

  // --- Duplicates, races and contradictions ---

  @Test
  void repeatedAnswersChangeNothing() throws Exception {
    UUID payment = create();
    String approval = example("risk.evaluation.completed", payment);
    send(RISK, payment, approval);
    send(RISK, payment, approval); // The same event again.
    evaluated(payment, "DECLINE"); // A late answer that no longer matters.
    awaitStatus(payment, "PENDING_PROCESSOR");
    UUID operation = operation(payment);
    completed(payment, operation, "CAPTURED", "APPROVED");
    completed(payment, operation, "CAPTURED", "APPROVED");
    settle();

    assertThat(status(payment)).isEqualTo("CAPTURED");
    assertThat(history(payment)).hasSize(5);
    assertThat(operation(payment)).isEqualTo(operation);
    assertThat(commands("processor.commands.v1", operation, 1)).hasSize(1);
  }

  @Test
  void contradictingOrForeignResultIsSetAsideForAPerson() throws Exception {
    UUID payment = create();
    UUID operation = approve(payment);
    completed(payment, operation, "DECLINED", "INSUFFICIENT_FUNDS");
    awaitStatus(payment, "DECLINED");

    completed(payment, operation, "CAPTURED", "APPROVED");
    completed(payment, UUID.randomUUID(), "CAPTURED", "APPROVED");

    var letters =
        TestKafka.read(
            PROCESSOR + ".payment-service.saga.dlq",
            2,
            m -> m.value().contains(payment.toString()));
    assertThat(letters).hasSize(2);
    assertThat(status(payment)).isEqualTo("DECLINED");
  }

  @Test
  void cancellingAndApprovingAtOnceLetsOneWin() throws Exception {
    for (int i = 0; i < 10; i++) {
      UUID payment = create();
      Callable<Integer> cancel = () -> cancel(payment).getStatus();
      Callable<Integer> approve =
          () -> {
            saga.riskEvaluated(UUID.randomUUID(), payment, PaymentSagaService.RiskDecision.APPROVE);
            return 0;
          };
      int cancelled;
      try (var executor = Executors.newFixedThreadPool(2)) {
        var results = executor.invokeAll(List.of(cancel, approve));
        cancelled = results.getFirst().get();
        results.getLast().get();
      }

      assertThat(status(payment)).isEqualTo(cancelled == 200 ? "CANCELLED" : "PENDING_PROCESSOR");
      assertThat(operation(payment) == null).isEqualTo(cancelled == 200);
    }
  }

  // --- Exit criterion: the saga continues from the database ---

  @Test
  void overdueRiskAnswerIsAskedForAgain() throws Exception {
    UUID payment = create();
    commands("risk.commands.v1", payment, 1);
    assertThat(saga.overdue(1_000)).as("not yet overdue").doesNotContain(payment);

    makeOverdue(payment);
    assertThat(saga.overdue(1_000)).contains(payment);
    saga.askAgain(payment);
    saga.askAgain(payment); // Another instance that found it overdue too.

    var requests = commands("risk.commands.v1", payment, 2);
    assertThat(requests).hasSize(2);
    assertThat(requests.get(1).data()).isEqualTo(requests.get(0).data());
    assertThat(saga.overdue(1_000)).doesNotContain(payment);
  }

  @Test
  void overdueProviderAnswerIsAskedForUnderTheSameOperation() throws Exception {
    UUID payment = create();
    UUID operation = approve(payment);
    commands("processor.commands.v1", operation, 1);

    makeOverdue(payment);
    saga.askAgain(payment);

    var requests = commands("processor.commands.v1", operation, 2);
    assertThat(requests).hasSize(2);
    assertThat(requests.get(1).data()).isEqualTo(requests.get(0).data());
    completed(payment, operation, "CAPTURED", "APPROVED");
    awaitStatus(payment, "CAPTURED");
    posted(payment, operation);
    settle();
    makeOverdue(payment);
    assertThat(saga.overdue(1_000)).as("nothing left to ask").doesNotContain(payment);
  }

  // --- Helpers ---

  /** The one status change published for a payment, as "status failureCode". */
  private String published(UUID payment) {
    var changes =
        TestKafka.read(
                "payment.events.v1",
                1,
                m ->
                    payment.toString().equals(m.key())
                        && m.value().contains("payment.status.changed"))
            .stream()
            .map(m -> codec.read(m.value()).data())
            .toList();
    assertThat(changes).hasSize(1);
    var change = changes.getFirst();
    return change.path("status").asText() + " " + change.path("failureCode").asText();
  }

  private UUID refund(UUID payment) throws Exception {
    var response =
        mvc.perform(
                post(url(payment) + "/refunds")
                    .header("Authorization", "ApiKey " + merchant.apiKey())
                    .header("Idempotency-Key", "refund-" + payment)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"amount\":40,\"reason\":\"CUSTOMER_REQUEST\"}"))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(202);
    return PublicId.REFUND
        .decode(JsonPath.read(response.getContentAsString(), "$.refundId"))
        .orElseThrow();
  }

  /** The published examples are about charges. This one becomes about a refund. */
  private static String ofRefund(String example, String typeField) {
    return example
        .replaceFirst("\"" + typeField + "\"\\s*:\\s*\"CHARGE\",", "")
        .replaceFirst("\"data\"\\s*:\\s*\\{", "\"data\": {\"" + typeField + "\": \"REFUND\",");
  }

  private void awaitRefund(UUID refund, String expected) {
    await()
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(
            () ->
                assertThat(
                        jdbc.sql("SELECT status FROM refunds WHERE id = :id")
                            .param("id", refund)
                            .query(String.class)
                            .single())
                    .isEqualTo(expected));
  }

  private UUID create() throws Exception {
    String reference = UUID.randomUUID().toString();
    var response =
        mvc.perform(
                post("/api/v1/payments")
                    .header("Authorization", "ApiKey " + merchant.apiKey())
                    .header("Idempotency-Key", reference)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(
                        """
                        {"merchantReference":"%s","amount":100,"currency":"INR",
                         "paymentMethodToken":"tok_test_visa_approved","captureMode":"AUTOMATIC"}
                        """
                            .formatted(reference)))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(202);
    return PublicId.PAYMENT
        .decode(JsonPath.read(response.getContentAsString(), "$.paymentId"))
        .orElseThrow();
  }

  private MockHttpServletResponse cancel(UUID payment) throws Exception {
    return mvc.perform(
            post(url(payment) + "/cancel")
                .header("Authorization", "ApiKey " + merchant.apiKey())
                .header("Idempotency-Key", "cancel-" + payment))
        .andReturn()
        .getResponse();
  }

  private String failureCode(UUID payment) throws Exception {
    String body =
        mvc.perform(get(url(payment)).header("Authorization", "ApiKey " + merchant.apiKey()))
            .andReturn()
            .getResponse()
            .getContentAsString();
    CONTRACT.assertMatches("Payment", body);
    return JsonPath.read(body, "$.failureCode");
  }

  private static String url(UUID payment) {
    return "/api/v1/payments/" + PublicId.PAYMENT.encode(payment);
  }

  private void evaluated(UUID payment, String decision) {
    send(RISK, payment, example("risk.evaluation.completed", payment).replace("APPROVE", decision));
  }

  /** Approves a payment and returns the operation the saga then asks for. */
  private UUID approve(UUID payment) {
    evaluated(payment, "APPROVE");
    awaitStatus(payment, "PENDING_PROCESSOR");
    return operation(payment);
  }

  private void completed(UUID payment, UUID operation, String outcome, String code) {
    send(
        PROCESSOR,
        operation,
        example("processor.operation.completed", payment, operation)
            .replace("CAPTURED", outcome)
            .replace("APPROVED", code));
  }

  private void posted(UUID payment, UUID operation) {
    send(LEDGER, operation, example("ledger.posting.completed", payment, operation));
  }

  private void send(String topic, UUID key, String event) {
    sent.add(UUID.fromString(JsonPath.read(event, "$.eventId")));
    kafka.send(topic, key.toString(), event).join();
  }

  private static String example(String type, UUID payment) {
    return example(type, payment, UUID.randomUUID());
  }

  private static String example(String type, UUID payment, UUID operation) {
    try (var in =
        SagaTest.class.getResourceAsStream("/contracts/events/examples/" + type + ".v1.json")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .replaceFirst("7fda7b91-0e8f-4c0a-b71b-6f9e30d6f1\\d\\d", UUID.randomUUID().toString())
          .replace("f91a8e00-7d16-4c93-a4f4-13ec5d13a202", payment.toString())
          .replace("c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80", operation.toString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private List<EventEnvelope> commands(String topic, UUID key, int expected) {
    return TestKafka.read(topic, expected, m -> key.toString().equals(m.key())).stream()
        .map(m -> codec.read(m.value()))
        .toList();
  }

  /** Waits until every event sent by this test was handled. */
  private void settle() {
    await()
        .atMost(Duration.ofSeconds(15))
        .until(
            () ->
                jdbc.sql("SELECT count(*) FROM inbox_processed_events WHERE event_id IN (:ids)")
                        .param("ids", sent)
                        .query(Long.class)
                        .single()
                    == sent.size());
  }

  private void makeOverdue(UUID payment) {
    jdbc.sql(
            """
            UPDATE payment_sagas SET next_request_at = now() - interval '1 second'
            WHERE payment_id = :id AND next_request_at IS NOT NULL
            """)
        .param("id", payment)
        .update();
  }

  private void awaitStatus(UUID payment, String expected) {
    await()
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(() -> assertThat(status(payment)).isEqualTo(expected));
  }

  private String status(UUID payment) {
    return column(payment, "status");
  }

  private String column(UUID payment, String name) {
    return jdbc.sql("SELECT " + name + " FROM payments WHERE id = :id")
        .param("id", payment)
        .query(String.class)
        .single();
  }

  private UUID operation(UUID payment) {
    return jdbc.sql("SELECT operation_id FROM payment_sagas WHERE payment_id = :id")
        .param("id", payment)
        .query((rs, row) -> Optional.ofNullable(rs.getObject(1, UUID.class)))
        .single()
        .orElse(null);
  }

  private String step(UUID payment) {
    return jdbc.sql("SELECT current_step FROM payment_sagas WHERE payment_id = :id")
        .param("id", payment)
        .query(String.class)
        .single();
  }

  private List<String> history(UUID payment) {
    return jdbc.sql(
            """
            SELECT to_status FROM payment_state_transitions WHERE payment_id = :id
            ORDER BY sequence
            """)
        .param("id", payment)
        .query(String.class)
        .list();
  }

  private long dailyUsage() {
    return jdbc.sql(
            "SELECT coalesce(sum(amount_minor), 0) FROM merchant_daily_usage WHERE merchant_id = :id")
        .param("id", merchant.id())
        .query(Long.class)
        .single();
  }
}
