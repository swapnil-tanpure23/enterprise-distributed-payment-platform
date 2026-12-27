package com.example.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.platform.kernel.PublicId;
import com.example.platform.test.MerchantServiceStub;
import com.example.platform.test.MerchantServiceStub.Merchant;
import com.example.platform.test.OpenApiContract;
import com.example.platform.test.TestDatabase;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest(properties = {"management.server.port=", "LOG_FORMAT="})
@AutoConfigureMockMvc
class PaymentApiTest {

  private static final MerchantServiceStub MERCHANTS = new MerchantServiceStub();
  private static final OpenApiContract CONTRACT = OpenApiContract.load("payment-service.v1.yaml");
  private static final String PAYMENTS = "/api/v1/payments";
  private static final int CONCURRENCY = 16;

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "payment_test");
    registry.add("MERCHANT_SERVICE_URL", MERCHANTS::baseUrl);
    // No broker listens here: accepting payments must not depend on Kafka.
    registry.add("KAFKA_BOOTSTRAP_SERVERS", () -> "localhost:1");
    registry.add("OUTBOX_POLL_INTERVAL", () -> "1h");
    registry.add("SAGA_POLL_INTERVAL", () -> "1h");
    // Its listener would take answers meant for SagaTest, which shares this Kafka.
    registry.add("spring.kafka.listener.auto-startup", () -> "false");
    registry.add("PAYMENT_SERVICE_PASSWORD", () -> "test-only-password");
  }

  @AfterEach
  void restoreMerchantService() {
    MERCHANTS.failing = false;
  }

  // --- Accepting and reading ---

  @Test
  void acceptsAndReadsAPayment() throws Exception {
    Merchant merchant = merchant();

    var created = create(merchant, "k1", body("ORDER-1", 12_550));

    assertThat(created.getStatus()).isEqualTo(202);
    assertThat(created.getHeader("Idempotency-Replayed")).isEqualTo("false");
    CONTRACT.assertMatches("Payment", created.getContentAsString());
    assertThat(this.<String>read(created, "$.status")).isEqualTo("PENDING_RISK");
    var fetched = send(merchant, get(this.<String>read(created, "$.statusUrl")));
    assertThat(fetched.getContentAsString()).isEqualTo(created.getContentAsString());
    assertThat(created.getContentAsString()).doesNotContain("tok_test");

    var history = send(merchant, get(this.<String>read(created, "$.statusUrl") + "/transitions"));
    CONTRACT.assertMatches("TransitionList", history.getContentAsString());
    assertThat(this.<List<String>>read(history, "$.items[*].to"))
        .containsExactly("CREATED", "VALIDATING", "PENDING_RISK");
  }

  // --- Phase 1 exit criterion: same key, same request, same payment ---

  @Test
  void repeatingARequestReturnsTheSamePayment() throws Exception {
    Merchant merchant = merchant();
    var first = create(merchant, "k1", body("ORDER-1", 100));

    // Same meaning, different field order and whitespace.
    var second =
        create(
            merchant,
            "k1",
            """
            { "captureMode":"AUTOMATIC", "paymentMethodToken":"tok_test_visa_approved",
              "currency":"INR",   "amount":100, "merchantReference":"ORDER-1" }
            """);

    assertThat(second.getStatus()).isEqualTo(202);
    assertThat(second.getHeader("Idempotency-Replayed")).isEqualTo("true");
    assertThat(second.getContentAsString()).isEqualTo(first.getContentAsString());
    assertThat(paymentCount(merchant)).isEqualTo(1);
    assertThat(dailyUsage(merchant)).isEqualTo(100);
  }

  @Test
  void concurrentIdenticalRequestsCreateOnePayment() throws Exception {
    Merchant merchant = merchant();

    var responses = concurrently(i -> () -> create(merchant, "same-key", body("ORDER-1", 100)));

    assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsOnly(202);
    assertThat(responses.stream().map(r -> this.<String>readUnchecked(r, "$.paymentId")).distinct())
        .hasSize(1);
    assertThat(responses)
        .filteredOn(r -> "false".equals(r.getHeader("Idempotency-Replayed")))
        .hasSize(1);
    assertThat(paymentCount(merchant)).isEqualTo(1);
    assertThat(dailyUsage(merchant)).isEqualTo(100);
  }

  @Test
  void replayStillWorksAfterTheMerchantIsSuspended() throws Exception {
    Merchant merchant = merchant();
    var first = create(merchant, "k1", body("ORDER-1", 100));
    Merchant suspended = withNewKey(merchant, "SUSPENDED");

    var replay = create(suspended, "k1", body("ORDER-1", 100));

    assertThat(replay.getContentAsString()).isEqualTo(first.getContentAsString());
    assertProblem(create(suspended, "k2", body("ORDER-2", 100)), 403, "MERCHANT_SUSPENDED");
  }

  // --- Phase 1 exit criterion: same key, changed request, conflict ---

  @ParameterizedTest
  @CsvSource({"ORDER-1,101", "ORDER-2,100"})
  void reusingAKeyForAnotherRequestConflicts(String reference, long amount) throws Exception {
    Merchant merchant = merchant();
    create(merchant, "k1", body("ORDER-1", 100));

    assertProblem(create(merchant, "k1", body(reference, amount)), 409, "IDEMPOTENCY_KEY_REUSED");
    assertThat(paymentCount(merchant)).isEqualTo(1);
  }

  @Test
  void rejectedRequestDoesNotUseUpItsKey() throws Exception {
    Merchant merchant = merchant();
    assertProblem(
        create(merchant, "k1", body("ORDER-1", 1_000_001)), 422, "TRANSACTION_LIMIT_EXCEEDED");

    assertThat(create(merchant, "k1", body("ORDER-1", 100)).getStatus()).isEqualTo(202);
  }

  @Test
  void merchantReferenceIsUniquePerMerchant() throws Exception {
    Merchant merchant = merchant();
    create(merchant, "k1", body("ORDER-1", 100));

    assertProblem(
        create(merchant, "k2", body("ORDER-1", 100)), 409, "DUPLICATE_MERCHANT_REFERENCE");
    assertThat(create(merchant(), "k2", body("ORDER-1", 100)).getStatus()).isEqualTo(202);
  }

  // --- Phase 1 exit criterion: merchant isolation ---

  @Test
  void merchantsCannotSeeOrTouchEachOthersPayments() throws Exception {
    Merchant owner = merchant();
    Merchant other = merchant();
    var created = create(owner, "k1", body("ORDER-1", 100));
    String url = read(created, "$.statusUrl");

    assertProblem(send(other, get(url)), 404, "PAYMENT_NOT_FOUND");
    assertProblem(send(other, get(url + "/transitions")), 404, "PAYMENT_NOT_FOUND");
    assertProblem(cancel(other, url, "c1"), 404, "PAYMENT_NOT_FOUND");
    var listed = send(other, get(PAYMENTS).param("merchantReference", "ORDER-1"));
    assertThat(this.<List<Object>>read(listed, "$.items")).isEmpty();
    assertThat(create(other, "k1", body("ORDER-9", 900)).getStatus())
        .as("idempotency keys are private to each merchant")
        .isEqualTo(202);
    assertThat(this.<String>read(send(owner, get(url)), "$.status")).isEqualTo("PENDING_RISK");
  }

  // --- Limits ---

  @Test
  void concurrentPaymentsCannotPassTheDailyLimit() throws Exception {
    Merchant merchant = MERCHANTS.merchant(100, 500);

    var responses = concurrently(i -> () -> create(merchant, "k" + i, body("ORDER-" + i, 100)));

    assertThat(responses).filteredOn(r -> r.getStatus() == 202).hasSize(5);
    for (var response : responses) {
      if (response.getStatus() != 202) {
        assertProblem(response, 422, "DAILY_LIMIT_EXCEEDED");
      }
    }
    assertThat(paymentCount(merchant)).isEqualTo(5);
    assertThat(dailyUsage(merchant)).isEqualTo(500);
  }

  @Test
  void currencyMustMatchTheMerchant() throws Exception {
    assertProblem(
        create(merchant(), "k1", body("ORDER-1", 100).replace("INR", "USD")),
        422,
        "CURRENCY_NOT_SUPPORTED");
  }

  // --- Cancellation ---

  @Test
  void cancellationIsIdempotentAndReleasesTheDailyLimit() throws Exception {
    Merchant merchant = merchant();
    String url = read(create(merchant, "k1", body("ORDER-1", 100)), "$.statusUrl");

    var responses = concurrently(i -> () -> cancel(merchant, url, "cancel-1"));

    assertThat(responses).extracting(MockHttpServletResponse::getStatus).containsOnly(200);
    for (var response : responses) {
      CONTRACT.assertMatches("Payment", response.getContentAsString());
      assertThat(this.<String>read(response, "$.status")).isEqualTo("CANCELLED");
    }
    assertThat(dailyUsage(merchant)).isZero();
    assertProblem(cancel(merchant, url, "cancel-2"), 409, "INVALID_STATE_TRANSITION");
    assertProblem(cancel(merchant, url, "k1"), 409, "IDEMPOTENCY_KEY_REUSED");
  }

  @Test
  void paymentAtTheProviderCannotBeCancelled() throws Exception {
    Merchant merchant = merchant();
    var created = create(merchant, "k1", body("ORDER-1", 100));
    jdbc.sql("UPDATE payments SET status = 'PENDING_PROCESSOR' WHERE id = :id")
        .param("id", PublicId.PAYMENT.decode(read(created, "$.paymentId")).orElseThrow())
        .update();

    assertProblem(
        cancel(merchant, read(created, "$.statusUrl"), "c1"), 409, "INVALID_STATE_TRANSITION");
    assertThat(dailyUsage(merchant)).isEqualTo(100);
  }

  // --- Listing ---

  @Test
  void pagesThroughEveryPaymentOnceNewestFirst() throws Exception {
    Merchant merchant = merchant();
    for (int i = 1; i <= 5; i++) {
      create(merchant, "k" + i, body("ORDER-" + i, 100));
    }

    List<String> seen = new ArrayList<>();
    String cursor = null;
    do {
      var request = get(PAYMENTS).param("limit", "2");
      if (cursor != null) {
        request.param("cursor", cursor);
      }
      var page = send(merchant, request);
      CONTRACT.assertMatches("PaymentPage", page.getContentAsString());
      seen.addAll(this.<List<String>>read(page, "$.items[*].merchantReference"));
      List<String> next = read(page, "$[?(@.nextCursor)].nextCursor");
      cursor = next.isEmpty() ? null : next.getFirst();
    } while (cursor != null);

    assertThat(seen).containsExactly("ORDER-5", "ORDER-4", "ORDER-3", "ORDER-2", "ORDER-1");
  }

  @Test
  void filtersTheList() throws Exception {
    Merchant merchant = merchant();
    create(merchant, "k1", body("ORDER-1", 100));
    var second = create(merchant, "k2", body("ORDER-2", 100));
    cancel(merchant, read(second, "$.statusUrl"), "c2");
    String secondCreatedAt = read(second, "$.createdAt");

    assertThat(references(merchant, "status", "CANCELLED")).containsExactly("ORDER-2");
    assertThat(references(merchant, "merchantReference", "ORDER-1")).containsExactly("ORDER-1");
    assertThat(references(merchant, "createdFrom", secondCreatedAt)).containsExactly("ORDER-2");
    assertThat(references(merchant, "createdTo", secondCreatedAt)).containsExactly("ORDER-1");
  }

  @ParameterizedTest
  @CsvSource({
    "limit,0,VALIDATION_FAILED",
    "limit,101,VALIDATION_FAILED",
    "cursor,not-a-cursor,VALIDATION_FAILED",
    "status,NONSENSE,MALFORMED_REQUEST"
  })
  void rejectsInvalidQueries(String name, String value, String code) throws Exception {
    assertProblem(send(merchant(), get(PAYMENTS).param(name, value)), 400, code);
  }

  // --- Input validation ---

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "\"amount\":100|\"amount\":0|VALIDATION_FAILED",
        "\"amount\":100|\"amount\":-5|VALIDATION_FAILED",
        "\"amount\":100|\"amount\":1.5|MALFORMED_REQUEST",
        "\"amount\":100|\"amount\":\"100\"|MALFORMED_REQUEST",
        "\"amount\":100|\"amount\":99999999999999999999|MALFORMED_REQUEST",
        "\"INR\"|\"XXX\"|MALFORMED_REQUEST",
        "\"AUTOMATIC\"|\"MANUAL\"|MALFORMED_REQUEST",
        "tok_test_visa_approved|4111111111111111|VALIDATION_FAILED",
        "\"amount\":100|\"amount\":100,\"cvv\":\"123\"|MALFORMED_REQUEST"
      })
  void rejectsInvalidBodies(String original, String replacement, String code) throws Exception {
    var response = create(merchant(), "k1", body("ORDER-1", 100).replace(original, replacement));

    assertProblem(response, 400, code);
    assertThat(response.getContentAsString())
        .as("input is not echoed back")
        .doesNotContain("4111111111111111");
  }

  @Test
  void idempotencyKeyIsRequiredAndWellFormed() throws Exception {
    Merchant merchant = merchant();
    var withoutKey =
        post(PAYMENTS).contentType(MediaType.APPLICATION_JSON).content(body("ORDER-1", 100));

    assertProblem(send(merchant, withoutKey), 400, "MALFORMED_REQUEST");
    assertProblem(create(merchant, "has space", body("ORDER-1", 100)), 400, "VALIDATION_FAILED");
  }

  // --- Authentication ---

  @Test
  void requestsWithoutAValidKeyAreRejected() throws Exception {
    Merchant unknown = MERCHANTS.merchant(1, 1);
    Merchant stranger =
        new Merchant(
            unknown.id(), "ppk_000000000000." + "A".repeat(43), "ACTIVE", unknown.currency(), 1, 1);

    assertProblem(mvc.perform(get(PAYMENTS)).andReturn().getResponse(), 401, "UNAUTHENTICATED");
    assertProblem(send(stranger, get(PAYMENTS)), 401, "UNAUTHENTICATED");
  }

  @Test
  void failsClosedWhenMerchantServiceIsDownAndRecovers() throws Exception {
    Merchant merchant = merchant();
    MERCHANTS.failing = true;
    assertProblem(create(merchant, "k1", body("ORDER-1", 100)), 503, "DEPENDENCY_UNAVAILABLE");
    assertThat(paymentCount(merchant)).isZero();

    MERCHANTS.failing = false;
    assertThat(create(merchant, "k1", body("ORDER-1", 100)).getStatus()).isEqualTo(202);
  }

  @Test
  void verifiedKeysAreCached() throws Exception {
    Merchant merchant = merchant();
    send(merchant, get(PAYMENTS));
    int calls = MERCHANTS.calls.get();

    send(merchant, get(PAYMENTS));

    assertThat(MERCHANTS.calls.get()).isEqualTo(calls);
  }

  // --- Helpers ---

  private static Merchant merchant() {
    return MERCHANTS.merchant(1_000_000, 10_000_000);
  }

  /** The same merchant under a fresh key, which sidesteps the credential cache. */
  private static Merchant withNewKey(Merchant m, String status) {
    String key = MERCHANTS.merchant(1, 1).apiKey();
    return MERCHANTS.put(
        new Merchant(m.id(), key, status, m.currency(), m.perTransaction(), m.daily()));
  }

  private static String body(String reference, long amount) {
    return """
        {"merchantReference":"%s","amount":%d,"currency":"INR",
         "paymentMethodToken":"tok_test_visa_approved","captureMode":"AUTOMATIC"}
        """
        .formatted(reference, amount);
  }

  private MockHttpServletResponse create(Merchant merchant, String key, String body)
      throws Exception {
    return send(
        merchant,
        post(PAYMENTS)
            .header("Idempotency-Key", key)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body));
  }

  private MockHttpServletResponse cancel(Merchant merchant, String url, String key)
      throws Exception {
    return send(merchant, post(url + "/cancel").header("Idempotency-Key", key));
  }

  private MockHttpServletResponse send(Merchant merchant, MockHttpServletRequestBuilder request)
      throws Exception {
    return mvc.perform(request.header("Authorization", "ApiKey " + merchant.apiKey()))
        .andReturn()
        .getResponse();
  }

  private List<String> references(Merchant merchant, String filter, String value) throws Exception {
    return read(send(merchant, get(PAYMENTS).param(filter, value)), "$.items[*].merchantReference");
  }

  private interface Task {
    Callable<MockHttpServletResponse> number(int i);
  }

  /** Runs the tasks at once, released together so that they really do collide. */
  private static List<MockHttpServletResponse> concurrently(Task task) throws Exception {
    var start = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(CONCURRENCY)) {
      List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
      for (int i = 0; i < CONCURRENCY; i++) {
        var call = task.number(i);
        futures.add(
            executor.submit(
                () -> {
                  start.await();
                  return call.call();
                }));
      }
      start.countDown();
      List<MockHttpServletResponse> responses = new ArrayList<>();
      for (var future : futures) {
        responses.add(future.get());
      }
      return responses;
    }
  }

  private long paymentCount(Merchant merchant) {
    return jdbc.sql("SELECT count(*) FROM payments WHERE merchant_id = :id")
        .param("id", merchant.id())
        .query(Long.class)
        .single();
  }

  private long dailyUsage(Merchant merchant) {
    return jdbc.sql(
            "SELECT coalesce(sum(amount_minor), 0) FROM merchant_daily_usage WHERE merchant_id = :id")
        .param("id", merchant.id())
        .query(Long.class)
        .single();
  }

  private static void assertProblem(MockHttpServletResponse response, int status, String code)
      throws Exception {
    String body = response.getContentAsString();
    assertThat(response.getStatus()).as(body).isEqualTo(status);
    assertThat(response.getContentType()).startsWith("application/problem+json");
    CONTRACT.assertMatches("Problem", body);
    assertThat(JsonPath.<String>read(body, "$.code")).isEqualTo(code);
  }

  private <T> T read(MockHttpServletResponse response, String path) throws Exception {
    return JsonPath.read(response.getContentAsString(), path);
  }

  private <T> T readUnchecked(MockHttpServletResponse response, String path) {
    try {
      return read(response, path);
    } catch (Exception e) {
      throw new AssertionError(e);
    }
  }
}
