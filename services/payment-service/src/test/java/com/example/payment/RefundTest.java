package com.example.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.payment.application.RefundService;
import com.example.payment.application.RefundService.OperationResult;
import com.example.payment.application.RefundService.Outcome;
import com.example.payment.domain.exception.PaymentException;
import com.example.platform.kernel.PublicId;
import com.example.platform.test.MerchantServiceStub;
import com.example.platform.test.MerchantServiceStub.Merchant;
import com.example.platform.test.OpenApiContract;
import com.example.platform.test.TestDatabase;
import com.jayway.jsonpath.JsonPath;
import java.io.UnsupportedEncodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Refunds without Kafka. The test calls the service where an answer would arrive. */
@SpringBootTest(properties = {"management.server.port=", "LOG_FORMAT="})
@AutoConfigureMockMvc
class RefundTest {

  private static final MerchantServiceStub MERCHANTS = new MerchantServiceStub();
  private static final OpenApiContract CONTRACT = OpenApiContract.load("payment-service.v1.yaml");
  private static final long CAPTURED = 10_000;

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private RefundService refunds;

  private final Merchant merchant = MERCHANTS.merchant(1_000_000, 10_000_000);

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "payment_refund_test");
    registry.add("MERCHANT_SERVICE_URL", MERCHANTS::baseUrl);
    registry.add("KAFKA_BOOTSTRAP_SERVERS", () -> "localhost:1");
    registry.add("OUTBOX_POLL_INTERVAL", () -> "1h");
    registry.add("SAGA_POLL_INTERVAL", () -> "1h");
    registry.add("spring.kafka.listener.auto-startup", () -> "false");
    registry.add("PAYMENT_SERVICE_PASSWORD", () -> "test-only-password");
  }

  // --- Exit criterion: concurrent refunds cannot exceed the refundable amount ---

  @Test
  void concurrentRefundsNeverExceedTheCapturedAmount() throws Exception {
    UUID payment = captured();

    var responses = concurrently(16, i -> refund(payment, "key-" + i, 3_000));

    assertThat(responses).filteredOn(r -> r.getStatus() == 202).hasSize(3);
    assertThat(responses)
        .filteredOn(r -> r.getStatus() != 202)
        .hasSize(13)
        .allSatisfy(r -> assertProblem(r, 422, "AMOUNT_EXCEEDS_REFUNDABLE"));
    assertThat(totals(payment)).isEqualTo("0 9000");
    assertThat(refundedInDatabase(payment)).isEqualTo(9_000);
  }

  @Test
  void refundsArrivingWhileOthersFinishNeverExceedTheCapturedAmount() throws Exception {
    for (int round = 0; round < 5; round++) {
      UUID payment = captured();
      List<UUID> first = new ArrayList<>();
      for (int i = 0; i < 4; i++) {
        first.add(id(refund(payment, "first-" + i + payment, 2_500)));
      }

      // Two of these succeed and two are declined, while new requests come in.
      concurrently(
          12,
          i -> {
            if (i < 4) {
              answer(payment, first.get(i), i % 2 == 0 ? Outcome.REFUNDED : Outcome.DECLINED);
              return null;
            }
            return refund(payment, "late-" + i + payment, 2_500);
          });

      assertThat(refundedInDatabase(payment)).isLessThanOrEqualTo(CAPTURED);
      long pending = pendingInDatabase(payment);
      assertThat(totals(payment)).isEqualTo("5000 " + pending);
      assertThat(refund(payment, "more-" + payment, CAPTURED - 5_000 - pending + 1).getStatus())
          .isEqualTo(422);
    }
  }

  @Test
  void databaseItselfRefusesToRefundMoreThanWasCaptured() throws Exception {
    UUID payment = captured();
    refund(payment, "k1", 6_000);

    assertThatThrownBy(
            () ->
                jdbc.sql("UPDATE payments SET refunded_minor = 4001 WHERE id = :id")
                    .param("id", payment)
                    .update())
        .isInstanceOf(DataIntegrityViolationException.class)
        .hasMessageContaining("refunds_stay_within_the_payment");
  }

  @Test
  void concurrentIdenticalRequestsRefundOnce() throws Exception {
    UUID payment = captured();

    var responses = concurrently(12, i -> refund(payment, "same-key", 1_000));

    assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsOnly(202);
    assertThat(responses.stream().map(RefundTest::id).distinct()).hasSize(1);
    assertThat(totals(payment)).isEqualTo("0 1000");
  }

  // --- The API ---

  @Test
  void partialRefundsAddUpAndTheRestCanBeRefundedLater() throws Exception {
    UUID payment = captured();

    var first = refund(payment, "k1", 2_500);
    CONTRACT.assertMatches("Refund", first.getContentAsString());
    assertThat(first.getHeader("Idempotency-Replayed")).isEqualTo("false");
    assertThat(this.<String>read(first, "$.status")).isEqualTo("PENDING_PROCESSOR");
    answer(payment, id(first), Outcome.REFUNDED);
    var second = refund(payment, "k2", 7_500);

    var view = send(get(url(payment)));
    CONTRACT.assertMatches("Payment", view.getContentAsString());
    assertThat(this.<String>read(view, "$.status")).isEqualTo("CAPTURED");
    assertThat(this.<Integer>read(view, "$.refundedAmount")).isEqualTo(2_500);
    assertThat(this.<Integer>read(view, "$.pendingRefundAmount")).isEqualTo(7_500);

    var list = send(get(url(payment) + "/refunds"));
    CONTRACT.assertMatches("RefundList", list.getContentAsString());
    assertThat(this.<List<String>>read(list, "$.items[*].status"))
        .containsExactly("PENDING_PROCESSOR", "SUCCEEDED");
    var one = send(get(this.<String>read(second, "$.statusUrl")));
    assertThat(one.getContentAsString()).isEqualTo(second.getContentAsString());
  }

  @Test
  void paymentWithoutRefundsDoesNotMentionThem() throws Exception {
    assertThat(send(get(url(captured()))).getContentAsString()).doesNotContain("efund");
  }

  @Test
  void repeatedRequestGetsTheFirstAnswerEvenWhenNothingIsLeft() throws Exception {
    UUID payment = captured();
    var first = refund(payment, "k1", CAPTURED);
    answer(payment, id(first), Outcome.REFUNDED);

    var second = refund(payment, "k1", CAPTURED);

    assertThat(second.getStatus()).isEqualTo(202);
    assertThat(second.getHeader("Idempotency-Replayed")).isEqualTo("true");
    assertThat(second.getContentAsString()).isEqualTo(first.getContentAsString());
  }

  @Test
  void keyCannotServeADifferentRequest() throws Exception {
    UUID payment = captured();
    refund(payment, "k1", 1_000);

    assertProblem(refund(payment, "k1", 1_001), 409, "IDEMPOTENCY_KEY_REUSED");
    assertProblem(refund(captured(), "k1", 1_000), 409, "IDEMPOTENCY_KEY_REUSED");
    assertThat(totals(payment)).isEqualTo("0 1000");
  }

  @Test
  void anotherMerchantsPaymentAndRefundDoNotExist() throws Exception {
    UUID payment = captured();
    var refund = refund(payment, "k1", 1_000);
    Merchant other = MERCHANTS.merchant(1_000_000, 10_000_000);

    assertProblem(refund(other, payment, "k1", 1_000), 404, "PAYMENT_NOT_FOUND");
    assertProblem(send(other, get(url(payment) + "/refunds")), 404, "PAYMENT_NOT_FOUND");
    assertProblem(
        send(other, get(this.<String>read(refund, "$.statusUrl"))), 404, "REFUND_NOT_FOUND");
    assertThat(totals(payment)).isEqualTo("0 1000");
  }

  @Test
  void refundIsFoundOnlyUnderItsOwnPayment() throws Exception {
    var refund = refund(captured(), "k1", 1_000);

    String elsewhere = url(captured()) + "/refunds/" + this.<String>read(refund, "$.refundId");

    assertProblem(send(get(elsewhere)), 404, "REFUND_NOT_FOUND");
  }

  @Test
  void onlyACapturedPaymentCanBeRefunded() throws Exception {
    assertProblem(refund(create(), "k1", 100), 409, "INVALID_STATE_TRANSITION");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"amount\":0,\"reason\":\"OTHER\"}",
        "{\"amount\":-5,\"reason\":\"OTHER\"}",
        "{\"amount\":1.5,\"reason\":\"OTHER\"}",
        "{\"amount\":100}",
        "{\"reason\":\"OTHER\"}",
        "{\"amount\":100,\"reason\":\"BECAUSE\"}",
        "{\"amount\":100,\"reason\":\"OTHER\",\"currency\":\"USD\"}"
      })
  void invalidRequestIsRejected(String body) throws Exception {
    UUID payment = captured();

    var response =
        send(
            post(url(payment) + "/refunds")
                .header("Idempotency-Key", "k1")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));

    assertThat(response.getStatus()).isEqualTo(400);
    CONTRACT.assertMatches("Problem", response.getContentAsString());
    assertThat(totals(payment)).isEqualTo("0 0");
  }

  @Test
  void recordsWhoAskedForTheRefund() throws Exception {
    UUID refund = id(refund(captured(), "k1", 1_000));

    assertThat(column(refund, "requested_by"))
        .isEqualTo(merchant.apiKey().substring(0, merchant.apiKey().indexOf('.')));
  }

  // --- Provider outcomes ---

  @ParameterizedTest
  @CsvSource({
    "REFUNDED,   SUCCEEDED,              10000 0, 1",
    "DECLINED,   DECLINED,               0 0,     0",
    "FAILED,     DECLINED,               0 0,     0",
    "UNRESOLVED, FAILED_REQUIRES_REVIEW, 0 10000, 0"
  })
  void outcomeDecidesWhatHappensToTheMoney(
      Outcome outcome, String status, String totals, int postings) throws Exception {
    UUID payment = captured();
    UUID refund = id(refund(payment, "k1", CAPTURED));
    refunds.providerOutcomeUnknown(UUID.randomUUID(), payment, refund);
    assertThat(column(refund, "status")).isEqualTo("PROCESSING_UNKNOWN");
    assertThat(totals(payment)).as("it may have happened").isEqualTo("0 10000");

    answer(payment, refund, outcome);

    assertThat(column(refund, "status")).isEqualTo(status);
    assertThat(totals(payment)).isEqualTo(totals);
    assertThat(events("ledger.posting.requested", refund)).isEqualTo(postings);
    assertThat(events("refund.status.changed", refund)).isEqualTo(1);
    assertThat(history(refund)).containsExactly("PENDING_PROCESSOR", "PROCESSING_UNKNOWN", status);
  }

  /** Reconciliation finds the answer days after everybody stopped asking. */
  @ParameterizedTest
  @CsvSource({"REFUNDED, SUCCEEDED, 10000 0, 1", "FAILED, DECLINED, 0 0, 0"})
  void refundInReviewAcceptsALateOutcome(
      Outcome outcome, String status, String totals, int postings) throws Exception {
    UUID payment = captured();
    UUID refund = id(refund(payment, "k1", CAPTURED));
    answer(payment, refund, Outcome.UNRESOLVED);
    assertThat(column(refund, "status")).isEqualTo("FAILED_REQUIRES_REVIEW");

    answer(payment, refund, outcome);

    assertThat(column(refund, "status")).isEqualTo(status);
    assertThat(totals(payment)).isEqualTo(totals);
    assertThat(events("ledger.posting.requested", refund)).isEqualTo(postings);
    assertThat(events("refund.status.changed", refund)).isEqualTo(2);
  }

  @Test
  void repeatedOutcomeCountsOnce() throws Exception {
    UUID payment = captured();
    UUID refund = id(refund(payment, "k1", 4_000));
    var result = result(payment, refund, Outcome.REFUNDED);
    UUID event = UUID.randomUUID();

    refunds.operationCompleted(event, result);
    refunds.operationCompleted(event, result); // The same event again.
    refunds.operationCompleted(UUID.randomUUID(), result); // The same answer in a new event.
    refunds.providerOutcomeUnknown(UUID.randomUUID(), payment, refund); // A late one.

    assertThat(totals(payment)).isEqualTo("4000 0");
    assertThat(events("ledger.posting.requested", refund)).isEqualTo(1);
    assertThat(events("refund.status.changed", refund)).isEqualTo(1);
  }

  @Test
  void contradictingOutcomeIsRefusedAndChangesNothing() throws Exception {
    UUID payment = captured();
    UUID refund = id(refund(payment, "k1", 4_000));
    answer(payment, refund, Outcome.DECLINED);

    assertThatThrownBy(() -> answer(payment, refund, Outcome.REFUNDED))
        .isInstanceOf(PaymentException.class);
    assertThatThrownBy(() -> answer(captured(), refund, Outcome.REFUNDED))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> refunds.ledgerPosted(UUID.randomUUID(), payment, refund))
        .isInstanceOf(IllegalStateException.class);

    assertThat(totals(payment)).isEqualTo("0 0");
  }

  @Test
  void overdueAnswersAreAskedForAgainUntilTheLedgerConfirms() throws Exception {
    UUID payment = captured();
    UUID refund = id(refund(payment, "k1", 4_000));
    assertThat(refunds.overdue(1_000)).doesNotContain(refund);

    makeOverdue(refund);
    assertThat(refunds.overdue(1_000)).contains(refund);
    refunds.askAgain(refund);
    refunds.askAgain(refund); // Another instance that found it overdue too.
    assertThat(events("processor.operation.requested", refund)).isEqualTo(2);

    answer(payment, refund, Outcome.REFUNDED);
    makeOverdue(refund);
    refunds.askAgain(refund);
    assertThat(events("processor.operation.requested", refund)).isEqualTo(2);
    assertThat(events("ledger.posting.requested", refund)).isEqualTo(2);

    refunds.ledgerPosted(UUID.randomUUID(), payment, refund);
    makeOverdue(refund);
    assertThat(refunds.overdue(1_000)).doesNotContain(refund);
  }

  // --- Helpers ---

  private interface Work {
    MockHttpServletResponse run(int i) throws Exception;
  }

  private static List<MockHttpServletResponse> concurrently(int tasks, Work work) throws Exception {
    try (var executor = Executors.newFixedThreadPool(tasks)) {
      var start = new CountDownLatch(1);
      List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
      for (int i = 0; i < tasks; i++) {
        int number = i;
        Callable<MockHttpServletResponse> task =
            () -> {
              start.await();
              return work.run(number);
            };
        futures.add(executor.submit(task));
      }
      start.countDown();
      List<MockHttpServletResponse> responses = new ArrayList<>();
      for (var future : futures) {
        responses.add(future.get());
      }
      return responses;
    }
  }

  private UUID create() throws Exception {
    String reference = UUID.randomUUID().toString();
    var response =
        send(
            post("/api/v1/payments")
                .header("Idempotency-Key", reference)
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"merchantReference":"%s","amount":%d,"currency":"INR",
                     "paymentMethodToken":"tok_test_visa_approved","captureMode":"AUTOMATIC"}
                    """
                        .formatted(reference, CAPTURED)));
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(202);
    return PublicId.PAYMENT.decode(this.read(response, "$.paymentId")).orElseThrow();
  }

  /** SagaTest covers how a payment gets here. */
  private UUID captured() throws Exception {
    UUID payment = create();
    jdbc.sql("UPDATE payments SET status = 'CAPTURED', provider_reference = 'sim_1' WHERE id = :id")
        .param("id", payment)
        .update();
    return payment;
  }

  private MockHttpServletResponse refund(UUID payment, String key, long amount) throws Exception {
    return refund(merchant, payment, key, amount);
  }

  private MockHttpServletResponse refund(Merchant by, UUID payment, String key, long amount)
      throws Exception {
    return send(
        by,
        post(url(payment) + "/refunds")
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"amount\":%d,\"reason\":\"CUSTOMER_REQUEST\"}".formatted(amount)));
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

  private void answer(UUID payment, UUID refund, Outcome outcome) {
    refunds.operationCompleted(UUID.randomUUID(), result(payment, refund, outcome));
  }

  private static OperationResult result(UUID payment, UUID refund, Outcome outcome) {
    return new OperationResult(refund, payment, outcome, "sim_2", "SOME_CODE");
  }

  private static UUID id(MockHttpServletResponse response) {
    try {
      return PublicId.REFUND
          .decode(JsonPath.read(response.getContentAsString(), "$.refundId"))
          .orElseThrow();
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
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

  private static String url(UUID payment) {
    return "/api/v1/payments/" + PublicId.PAYMENT.encode(payment);
  }

  /** "refunded pending", as stored on the payment. */
  private String totals(UUID payment) {
    return jdbc.sql(
            "SELECT refunded_minor || ' ' || refund_pending_minor FROM payments WHERE id = :id")
        .param("id", payment)
        .query(String.class)
        .single();
  }

  private long refundedInDatabase(UUID payment) {
    return sum(payment, "status <> 'DECLINED'");
  }

  private long pendingInDatabase(UUID payment) {
    return sum(payment, "status NOT IN ('DECLINED', 'SUCCEEDED')");
  }

  private long sum(UUID payment, String condition) {
    return jdbc.sql(
            "SELECT coalesce(sum(amount_minor), 0) FROM refunds WHERE payment_id = :id AND "
                + condition)
        .param("id", payment)
        .query(Long.class)
        .single();
  }

  private String column(UUID refund, String name) {
    return jdbc.sql("SELECT " + name + " FROM refunds WHERE id = :id")
        .param("id", refund)
        .query(String.class)
        .single();
  }

  private List<String> history(UUID refund) {
    return jdbc.sql(
            "SELECT to_status FROM refund_state_transitions WHERE refund_id = :id ORDER BY id")
        .param("id", refund)
        .query(String.class)
        .list();
  }

  private long events(String type, UUID refund) {
    return jdbc.sql(
            "SELECT count(*) FROM outbox_events WHERE event_type = :type AND aggregate_id = :id")
        .param("type", type)
        .param("id", refund)
        .query(Long.class)
        .single();
  }

  private void makeOverdue(UUID refund) {
    jdbc.sql(
            """
            UPDATE refunds SET next_request_at = now() - interval '1 second'
            WHERE id = :id AND next_request_at IS NOT NULL
            """)
        .param("id", refund)
        .update();
  }
}
