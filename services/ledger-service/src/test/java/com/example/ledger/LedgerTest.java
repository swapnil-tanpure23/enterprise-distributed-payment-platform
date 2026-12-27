package com.example.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.example.ledger.application.LedgerQueryService;
import com.example.ledger.application.PostingService;
import com.example.ledger.application.PostingService.Movement;
import com.example.ledger.domain.model.Journal;
import com.example.ledger.domain.port.Balances.Check;
import com.example.platform.kernel.CurrencyCode;
import com.example.platform.kernel.PublicId;
import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.platform.test.OpenApiContract;
import com.example.platform.test.TestDatabase;
import com.example.platform.test.TestKafka;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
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
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "LOG_FORMAT=",
      "management.server.port=",
      "app.consumer.retry.initial-interval=20ms",
      "app.consumer.retry.max-interval=50ms",
      "app.consumer.retry.max-retries=1"
    })
@AutoConfigureObservability
@AutoConfigureMockMvc
class LedgerTest {

  private static final OpenApiContract CONTRACT = OpenApiContract.load("ledger-service.v1.yaml");
  private static final String COMMANDS = "ledger.commands.v1";
  private static final Check PASSED = new Check(0, 0);

  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transactions;
  @Autowired private MockMvc mvc;
  @Autowired private EventCodec codec;
  @Autowired private PostingService postings;
  @Autowired private LedgerQueryService ledger;

  private final UUID merchant = UUID.randomUUID();
  private final UUID payment = UUID.randomUUID();
  private final UUID operation = UUID.randomUUID();

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "ledger_test");
    registry.add("KAFKA_BOOTSTRAP_SERVERS", TestKafka::bootstrapServers);
    registry.add("OUTBOX_POLL_INTERVAL", () -> "50ms");
    registry.add("FINANCE_ANALYST_PASSWORD", () -> "test-only-password");
  }

  /** Whatever a test did, the ledger must still be sound. */
  @AfterEach
  void ledgerIsSound() {
    assertThat(ledger.check()).isEqualTo(PASSED);
  }

  // --- Posting ---

  @Test
  void capturedPaymentIsPostedAndReported() throws Exception {
    send(request());

    EventEnvelope answer = answers(1).getFirst();

    assertThat(answer.eventType()).isEqualTo("ledger.posting.completed");
    assertThat(answer.correlationId()).isEqualTo("corr-123");
    String journals = journals();
    CONTRACT.assertMatches("Journals", journals);
    assertThat(answer.data().path("journalId").asText())
        .isEqualTo(JsonPath.read(journals, "$.items[0].journalId"));
    assertThat(JsonPath.<Object>read(journals, "$.items[0].postedBy")).isEqualTo("payment-service");
    assertThat(lines())
        .containsExactly(
            "PROCESSOR_CLEARING:INR 12550 0", "MERCHANT_PAYABLE:INR:" + merchant + " 0 12550");
    assertThat(owedToMerchant()).isEqualTo(12_550);
  }

  @Test
  void balancesAddUpOverManyPayments() throws Exception {
    long owedBefore = processorOwes();
    for (long amount : List.of(100, 250, 9_999)) {
      capture(UUID.randomUUID(), amount);
    }

    assertThat(owedToMerchant()).isEqualTo(10_349);
    assertThat(processorOwes() - owedBefore).isEqualTo(10_349);
  }

  @Test
  void refundReversesPartOfTheCapture() throws Exception {
    capture(UUID.randomUUID(), 20_000);

    send(request().replace("PAYMENT_CAPTURE", "REFUND"));

    assertThat(answers(1).getFirst().data().path("postingType").asText()).isEqualTo("REFUND");
    assertThat(lines())
        .endsWith(
            "MERCHANT_PAYABLE:INR:" + merchant + " 12550 0", "PROCESSOR_CLEARING:INR 0 12550");
    assertThat(owedToMerchant()).isEqualTo(7_450);
    CONTRACT.assertMatches("Journals", journals());
  }

  // --- Exit criterion: a duplicate command creates no duplicate journal ---

  @Test
  void repeatedCommandIsAnsweredAgainButPostedOnce() throws Exception {
    String command = request();
    send(command);
    send(command); // The same event again.
    send(request()); // Asked again, as a new event.

    var answers = answers(2);
    assertThat(answers).hasSize(2);
    assertThat(answers.get(1).data()).isEqualTo(answers.get(0).data());
    assertThat(lines()).hasSize(2);
    assertThat(owedToMerchant()).isEqualTo(12_550);
  }

  @Test
  void simultaneousDuplicatesPostOnce() throws Exception {
    List<Callable<Void>> attempts = new ArrayList<>();
    for (int i = 0; i < 8; i++) {
      attempts.add(
          () -> {
            capture(operation, 500);
            return null;
          });
    }
    runTogether(attempts);

    assertThat(owedToMerchant()).isEqualTo(500);
  }

  @Test
  void sameOperationWithAnotherAmountIsSetAside() throws Exception {
    send(request());
    answers(1);

    send(request().replace("12550", "99"));

    assertThat(deadLetters()).hasSize(1);
    assertThat(owedToMerchant()).isEqualTo(12_550);
  }

  @ParameterizedTest
  @CsvSource({
    "ledger.posting.requested,ledger.posting.erased",
    "INR,XXX",
    "PAYMENT_CAPTURE,ADJUSTMENT"
  })
  void commandItCannotCarryOutIsSetAside(String original, String replacement) throws Exception {
    send(request().replace(original, replacement));

    assertThat(deadLetters()).hasSize(1);
    assertThat(lines()).isEmpty();
  }

  // --- Exit criterion: an unbalanced journal is rejected ---

  @Test
  void unbalancedAdjustmentIsRefused() throws Exception {
    capture(operation, 500);

    var refused = adjust(UUID.randomUUID(), 100, 99);

    assertThat(refused.getStatus()).isEqualTo(422);
    CONTRACT.assertMatches("Problem", refused.getContentAsString());
    assertThat(JsonPath.<String>read(refused.getContentAsString(), "$.code"))
        .isEqualTo("JOURNAL_UNBALANCED");
    assertThat(owedToMerchant()).isEqualTo(500);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        // stated lines | lines as (number, account, currency, debit, credit) | complaint
        "2 | (1,'INR','INR',100,0),(2,'INR','INR',0,99)                      | not balanced",
        "2 | (1,'INR','INR',100,0),(2,'USD','USD',0,100)                     | not balanced",
        "3 | (1,'INR','INR',100,0),(2,'INR','INR',0,100)                     | stated number",
        "2 | (1,'INR','INR',100,0),(2,'INR','INR',0,99),(3,'INR','INR',0,1)  | stated number",
        "2 | (1,'INR','USD',100,0),(2,'INR','USD',0,100)                     | foreign key",
        "2 | (1,'INR','INR',100,100),(2,'INR','INR',0,100)                   | check constraint",
        "1 | (1,'INR','INR',100,0)                                           | check constraint",
      })
  void databaseRefusesABadJournalEvenWithoutTheApplication(
      int stated, String lines, String complaint) {
    assertThatThrownBy(() -> transactions.executeWithoutResult(tx -> insert(stated, lines)))
        .hasStackTraceContaining(complaint);
  }

  @Test
  void databaseRefusesAJournalWithoutLines() {
    assertThatThrownBy(() -> insertHeader(UUID.randomUUID(), 2))
        .hasStackTraceContaining("stated number");
  }

  // --- Posted journals never change ---

  @Test
  void linesCannotBeAddedToAPostedJournal() throws Exception {
    capture(operation, 500);

    // Balanced by themselves, and still an alteration.
    assertThatThrownBy(
            () ->
                transactions.executeWithoutResult(
                    tx -> insertLines(journalId(), "(3,'INR','INR',7,0),(4,'INR','INR',0,7)")))
        .hasStackTraceContaining("stated number");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "UPDATE journal_lines SET debit_minor = debit_minor + 1 WHERE debit_minor > 0",
        "DELETE FROM journal_lines",
        "TRUNCATE journal_lines",
        "UPDATE journal_transactions SET description = 'x'",
        "DELETE FROM journal_transactions",
        "TRUNCATE journal_transactions CASCADE",
        "UPDATE ledger_accounts SET account_type = 'ASSET'",
      })
  void nothingPostedCanBeChanged(String statement) {
    capture(operation, 500);

    assertThatThrownBy(() -> jdbc.sql(statement).update()).hasStackTraceContaining("append-only");
  }

  @Test
  void mistakeIsCorrectedByAnotherJournal() throws Exception {
    capture(operation, 500);
    UUID correction = UUID.randomUUID();

    var posted = adjust(correction, 200, 200);

    assertThat(posted.getStatus()).as(posted.getContentAsString()).isEqualTo(200);
    CONTRACT.assertMatches("Journal", posted.getContentAsString());
    assertThat(JsonPath.<String>read(posted.getContentAsString(), "$.postedBy"))
        .isEqualTo("finance-analyst");
    assertThat(adjust(correction, 200, 200).getContentAsString())
        .as("repeating it posts nothing new")
        .isEqualTo(posted.getContentAsString());
    assertThat(adjust(correction, 300, 300).getStatus()).isEqualTo(409);
    assertThat(owedToMerchant()).isEqualTo(300);
    assertThat(JsonPath.<List<String>>read(journals(), "$.items[*].type"))
        .containsExactly("PAYMENT_CAPTURE", "ADJUSTMENT");
  }

  // --- Exit criterion: rebuilt balances match the journals ---

  @Test
  void rebuildRepairsWrongMissingAndInventedBalances() throws Exception {
    capture(operation, 500);
    UUID other = UUID.randomUUID();
    postings(other, UUID.randomUUID(), 700);
    jdbc.sql("UPDATE account_balance_projection SET balance_minor = 1 WHERE account_id = :id")
        .param("id", accountOf(merchant))
        .update();
    jdbc.sql("DELETE FROM account_balance_projection WHERE account_id = :id")
        .param("id", accountOf(other))
        .update();
    jdbc.sql(
            """
            INSERT INTO account_balance_projection (account_id, balance_minor)
            SELECT id, 5 FROM ledger_accounts WHERE account_code = 'PROCESSOR_CLEARING:JPY'
            """)
        .update();
    assertThat(ledger.check()).isEqualTo(new Check(0, 3));

    var response = asAnalyst(post("/api/v1/ledger/balances/rebuild"));

    CONTRACT.assertMatches("Check", response.getContentAsString());
    assertThat(JsonPath.<Integer>read(response.getContentAsString(), "$.wrongBalances"))
        .isEqualTo(3);
    assertThat(owedToMerchant()).isEqualTo(500);
    assertThat(asAnalyst(get("/api/v1/ledger/check")).getContentAsString())
        .contains("\"passed\":true");
  }

  @Test
  void rebuildingWhilePaymentsArePostedLosesNothing() throws Exception {
    List<Callable<Void>> work = new ArrayList<>();
    for (int i = 0; i < 100; i++) {
      work.add(
          () -> {
            capture(UUID.randomUUID(), 10);
            return null;
          });
      if (i % 10 == 0) {
        work.add(
            () -> {
              ledger.rebuildBalances("test");
              return null;
            });
      }
    }
    runTogether(work);

    assertThat(owedToMerchant()).isEqualTo(1_000);
    assertThat(ledger.check()).isEqualTo(PASSED);
  }

  @Test
  void rebuildWaitsForAMerchantsFirstPosting() throws Exception {
    try (var executor = Executors.newSingleThreadExecutor()) {
      var rebuild =
          transactions.execute(
              tx -> {
                capture(operation, 500); // Adds a balance row that nobody else can see yet.
                var started = executor.submit(() -> ledger.rebuildBalances("test"));
                await().pollInSameThread().until(this::someoneWaitsForALock);
                return started;
              });
      rebuild.get();
    }

    assertThat(owedToMerchant()).isEqualTo(500);
  }

  // --- API ---

  @Test
  void apiIsForFinanceAnalystsOnly() throws Exception {
    var anonymous = mvc.perform(get("/api/v1/ledger/accounts")).andReturn().getResponse();
    var wrong =
        mvc.perform(get("/api/v1/ledger/accounts").with(httpBasic("finance-analyst", "guess")))
            .andReturn()
            .getResponse();

    assertThat(anonymous.getStatus()).isEqualTo(401);
    assertThat(wrong.getStatus()).isEqualTo(401);
  }

  @Test
  void accountsAreListedPageByPage() throws Exception {
    capture(operation, 500);

    String first = asAnalyst(get("/api/v1/ledger/accounts?limit=1")).getContentAsString();
    String code = JsonPath.read(first, "$.items[0].code");
    String second =
        asAnalyst(get("/api/v1/ledger/accounts?limit=1&after=" + code)).getContentAsString();

    CONTRACT.assertMatches("Accounts", first);
    assertThat(JsonPath.<String>read(second, "$.items[0].code")).isGreaterThan(code);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"description\":\"x\",\"entries\":[]}",
        "{\"description\":\"x\",\"entries\":[null,null]}",
        "{\"entries\":[{\"account\":\"a\",\"side\":\"DEBIT\",\"amount\":1},"
            + "{\"account\":\"a\",\"side\":\"CREDIT\",\"amount\":1}]}",
        "{\"description\":\"x\",\"entries\":[{\"account\":\"a\",\"side\":\"DEBIT\",\"amount\":0},"
            + "{\"account\":\"a\",\"side\":\"CREDIT\",\"amount\":0}]}",
        "{\"description\":\"x\",\"entries\":[{\"account\":\"a\",\"side\":\"DEBIT\",\"amount\":1.5},"
            + "{\"account\":\"a\",\"side\":\"CREDIT\",\"amount\":1.5}]}",
      })
  void malformedAdjustmentIsRefused(String body) throws Exception {
    var response = asAnalyst(put("/api/v1/ledger/adjustments/" + operation).content(body));

    assertThat(response.getStatus()).isEqualTo(400);
    CONTRACT.assertMatches("Problem", response.getContentAsString());
  }

  @Test
  void adjustmentToAnUnknownAccountIsRefused() throws Exception {
    var response = adjust(UUID.randomUUID(), 1, 1); // This merchant has no account yet.

    assertThat(response.getStatus()).isEqualTo(422);
    assertThat(response.getContentAsString()).contains("ACCOUNT_NOT_FOUND");
  }

  // --- Helpers ---

  private void capture(UUID operationId, long amount) {
    postings(merchant, operationId, amount);
  }

  private void postings(UUID merchantId, UUID operationId, long amount) {
    move(Journal.Type.PAYMENT_CAPTURE, merchantId, operationId, amount);
  }

  private void move(Journal.Type type, UUID merchantId, UUID operationId, long amount) {
    postings.postMovement(
        UUID.randomUUID(),
        "payment-service",
        new Movement(type, operationId, payment, merchantId, amount, CurrencyCode.INR));
  }

  private static void runTogether(List<Callable<Void>> work) throws Exception {
    try (var executor = Executors.newFixedThreadPool(5)) {
      for (var done : executor.invokeAll(work)) {
        done.get();
      }
    }
  }

  /** Moves money from the merchant back to the processor. */
  private MockHttpServletResponse adjust(UUID operationId, long debit, long credit)
      throws Exception {
    return asAnalyst(
        put("/api/v1/ledger/adjustments/" + operationId)
            .content(
                """
                {"paymentId":"%s","description":"Captured too much","entries":[
                  {"account":"MERCHANT_PAYABLE:INR:%s","side":"DEBIT","amount":%d},
                  {"account":"PROCESSOR_CLEARING:INR","side":"CREDIT","amount":%d}]}
                """
                    .formatted(PublicId.PAYMENT.encode(payment), merchant, debit, credit)));
  }

  private MockHttpServletResponse asAnalyst(MockHttpServletRequestBuilder request)
      throws Exception {
    return mvc.perform(
            request
                .with(httpBasic("finance-analyst", "test-only-password"))
                .contentType(MediaType.APPLICATION_JSON))
        .andReturn()
        .getResponse();
  }

  private String journals() throws Exception {
    return asAnalyst(get("/api/v1/ledger/journals?paymentId=" + PublicId.PAYMENT.encode(payment)))
        .getContentAsString();
  }

  private long owedToMerchant() throws Exception {
    String accounts =
        asAnalyst(get("/api/v1/ledger/accounts?merchantId=" + PublicId.MERCHANT.encode(merchant)))
            .getContentAsString();
    CONTRACT.assertMatches("Accounts", accounts);
    return JsonPath.<Number>read(accounts, "$.items[0].balance").longValue();
  }

  private boolean someoneWaitsForALock() {
    return jdbc.sql("SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted)")
        .query(Boolean.class)
        .single();
  }

  private long processorOwes() {
    return ledger.balances(null, "PROCESSOR_CLEARING:H", 1).getFirst().balanceMinor();
  }

  private List<String> lines() {
    return jdbc.sql(
            """
            SELECT a.account_code || ' ' || l.debit_minor || ' ' || l.credit_minor
            FROM journal_transactions t JOIN journal_lines l ON l.journal_transaction_id = t.id
                JOIN ledger_accounts a ON a.id = l.account_id
            WHERE t.payment_id = :id ORDER BY t.posted_at, l.line_number
            """)
        .param("id", payment)
        .query(String.class)
        .list();
  }

  private UUID journalId() {
    return jdbc.sql("SELECT id FROM journal_transactions WHERE source_operation_id = :id")
        .param("id", operation)
        .query(UUID.class)
        .single();
  }

  private UUID accountOf(UUID owner) {
    return jdbc.sql("SELECT id FROM ledger_accounts WHERE owner_reference = :id")
        .param("id", owner)
        .query(UUID.class)
        .single();
  }

  private void insert(int statedLines, String lines) {
    UUID journal = UUID.randomUUID();
    insertHeader(journal, statedLines);
    insertLines(journal, lines);
  }

  private void insertHeader(UUID journal, int statedLines) {
    jdbc.sql(
            """
            INSERT INTO journal_transactions (id, source_operation_id, transaction_type,
                description, line_count, posted_by, correlation_id, posted_at)
            VALUES (:id, :id, 'ADJUSTMENT', 'By hand', :lines, 'test', 'corr', now())
            """)
        .param("id", journal)
        .param("lines", statedLines)
        .update();
  }

  /** Each line names its account by currency and states the line's own currency separately. */
  private void insertLines(UUID journal, String lines) {
    jdbc.sql(
            """
            INSERT INTO journal_lines (journal_transaction_id, line_number, account_id, currency,
                                       debit_minor, credit_minor)
            SELECT :id, v.number, a.id, v.currency, v.debit, v.credit
            FROM (VALUES %s) AS v (number, account, currency, debit, credit)
                JOIN ledger_accounts a ON a.account_code = 'PROCESSOR_CLEARING:' || v.account
            """
                .formatted(lines))
        .param("id", journal)
        .update();
  }

  /** The published example with its own IDs, so these tests follow the contract. */
  private String request() {
    try (var in =
        LedgerTest.class.getResourceAsStream(
            "/contracts/events/examples/ledger.posting.requested.v1.json")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .replace("7fda7b91-0e8f-4c0a-b71b-6f9e30d6f117", UUID.randomUUID().toString())
          .replace("c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80", operation.toString())
          .replace("f91a8e00-7d16-4c93-a4f4-13ec5d13a202", payment.toString())
          .replace("2e5c1f0a-93b7-4d0e-8a55-0d7c6f1b9e34", merchant.toString());
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void send(String command) {
    kafka.send(COMMANDS, operation.toString(), command).join();
  }

  private List<EventEnvelope> answers(int expected) {
    return TestKafka.read("ledger.events.v1", expected, m -> operation.toString().equals(m.key()))
        .stream()
        .map(m -> codec.read(m.value()))
        .toList();
  }

  private List<?> deadLetters() {
    return TestKafka.read(
        COMMANDS + ".ledger-service.posting.dlq", 1, m -> operation.toString().equals(m.key()));
  }
}
