package com.example.reconciliation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.EventEnvelope;
import com.example.platform.simulator.ProviderSimulator;
import com.example.platform.test.OpenApiContract;
import com.example.platform.test.TestDatabase;
import com.example.platform.test.TestKafka;
import com.example.reconciliation.application.ImportService;
import com.example.reconciliation.application.MatchingService;
import com.example.reconciliation.domain.model.Operation;
import com.example.reconciliation.domain.model.Operation.Outcome;
import com.example.reconciliation.domain.model.Operation.Type;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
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

/** Each test starts with empty tables. The import schedule is off, so tests decide when it runs. */
@SpringBootTest(
    properties = {
      "LOG_FORMAT=",
      "management.server.port=",
      "RECONCILIATION_POLL_INTERVAL=1h",
      "RECONCILIATION_CLOCK_TOLERANCE=1s",
      "app.reconciliation.max-file-bytes=1000000",
      "app.consumer.retry.initial-interval=20ms",
      "app.consumer.retry.max-interval=50ms",
      "app.consumer.retry.max-retries=1"
    })
@AutoConfigureObservability
@AutoConfigureMockMvc
class ReconciliationTest {

  private static final OpenApiContract CONTRACT =
      OpenApiContract.load("reconciliation-service.v1.yaml");
  private static final String API = "/api/v1/reconciliation";
  private static final String PASSWORD = "test-only-password";
  private static final Path DIRECTORY = directory();

  /** A whole hour that is long over. */
  private static final Instant HOUR =
      Instant.now().truncatedTo(ChronoUnit.HOURS).minus(5, ChronoUnit.HOURS);

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private EventCodec codec;
  @Autowired private ImportService imports;
  @Autowired private MatchingService matching;
  @Autowired private MeterRegistry meters;

  private final List<String> rows = new ArrayList<>();

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "reconciliation_test");
    registry.add("KAFKA_BOOTSTRAP_SERVERS", TestKafka::bootstrapServers);
    registry.add("OUTBOX_POLL_INTERVAL", () -> "50ms");
    registry.add("FINANCE_ANALYST_PASSWORD", () -> PASSWORD);
    registry.add("RECONCILIATION_FILES_DIRECTORY", DIRECTORY::toString);
  }

  @BeforeEach
  void startEmpty() {
    jdbc.sql("ALTER TABLE exception_decisions DISABLE TRIGGER USER").update();
    jdbc.sql(
            """
            TRUNCATE settlement_files, settlement_rows, operations, reconciliation_exceptions,
                exception_decisions
            """)
        .update();
    jdbc.sql("ALTER TABLE exception_decisions ENABLE TRIGGER USER").update();
  }

  // --- Exit criterion: importing the same file again duplicates nothing ---

  @Test
  void sameFileIsImportedOnce() throws Exception {
    Operation charge = known(charge(Outcome.CAPTURED));
    list(charge);
    listed("stl_x", "sim_x", null, "CAPTURED", 5, "INR", HOUR); // An exception.
    String content = file(HOUR, 1);
    put("a.csv", content);
    String before = everything();

    put("a.csv", content);
    put("renamed.csv", content);

    assertThat(everything()).isEqualTo(before);
    assertThat(count("settlement_files")).isEqualTo(1);
    assertThat(count("settlement_rows")).isEqualTo(2);
    assertThat(count("reconciliation_exceptions")).isEqualTo(1);
    assertThat(Files.list(DIRECTORY.resolve("input"))).isEmpty();
  }

  @Test
  void simultaneousImportsOfOneFileStoreItOnce() throws Exception {
    list(known(charge(Outcome.CAPTURED)));
    Files.writeString(DIRECTORY.resolve("input/same.csv"), file(HOUR, 1));

    Callable<Void> importer =
        () -> {
          imports.importWaiting();
          return null;
        };
    try (var executor = Executors.newFixedThreadPool(4)) {
      for (var done : executor.invokeAll(List.of(importer, importer, importer, importer))) {
        done.get();
      }
    }

    assertThat(count("settlement_files")).isEqualTo(1);
    assertThat(count("settlement_rows")).isEqualTo(1);
  }

  @Test
  void overlappingFileRepeatsRowsWithoutCountingThemTwice() throws Exception {
    list(known(charge(Outcome.CAPTURED)));
    put("first.csv", file(HOUR, 1));
    list(known(charge(Outcome.CAPTURED)));

    String report = put("longer.csv", file(HOUR, 2));

    assertThat(JsonPath.<Map<String, Integer>>read(report, "$.rows"))
        .isEqualTo(Map.of("REPEATED", 1, "MATCHED", 1));
    assertThat(JsonPath.<Integer>read(report, "$.totals[0].captured")).isEqualTo(12_550);
    assertThat(ok(get(API + "/exceptions?status=OPEN"))).isEqualTo("{\"items\":[]}");
  }

  @Test
  void reprocessingChangesNothingAndKeepsDecisions() throws Exception {
    listed("stl_1", "sim_1", null, "CAPTURED", 5, "INR", HOUR);
    listed("stl_2", "sim_2", null, "CAPTURED", 5, "INR", HOUR);
    rows.add("broken");
    String report = put("a.csv", file(HOUR, 1));
    decide(exception("INVALID_ROW"), "close", 200);
    decide(exception("MISSING_INTERNAL"), "close", 200); // One of two.
    String before = everything();

    var again = call(post(API + "/files/" + fileId(report) + "/reprocess"));

    assertThat(again.getContentAsString()).isEqualTo(report);
    assertThat(everything()).isEqualTo(before);
  }

  // --- Exit criterion: every row is matched or has an explicit category ---

  @Test
  void everyRowGetsItsCategory() throws Exception {
    Operation matched = known(charge(Outcome.CAPTURED));
    Operation refund = known(operation(Type.REFUND, Outcome.REFUNDED, "sim_refund"));
    Operation otherAmount = known(charge(Outcome.CAPTURED));
    Operation declined = known(charge(Outcome.DECLINED));
    Operation late = known(charge(Outcome.CAPTURED));
    Operation unresolved = known(charge(Outcome.UNRESOLVED));
    list(matched);
    list(refund);
    listed("stl_a", ref(otherAmount), id(otherAmount), "CAPTURED", 12_551, "INR", during());
    listed("stl_b", ref(declined), id(declined), "CAPTURED", 12_550, "INR", during());
    listed("stl_c", "sim_other", id(late), "CAPTURED", 12_550, "INR", during());
    listed("stl_d", "sim_found", id(unresolved), "CAPTURED", 12_550, "INR", during());
    listed("stl_e", "sim_unknown", UUID.randomUUID().toString(), "CAPTURED", 1, "INR", during());
    listed("stl_f", ref(matched), id(matched), "CAPTURED", 12_550, "INR", during()); // Again.
    rows.add("=HYPERLINK(1),2");

    String report = put("day.csv", file(HOUR, 1));

    CONTRACT.assertMatches("Report", report);
    assertThat(JsonPath.<Map<String, Integer>>read(report, "$.rows"))
        .isEqualTo(
            Map.of(
                "MATCHED", 2,
                "AMOUNT_MISMATCH", 1,
                "STATUS_MISMATCH", 1,
                "REFERENCE_MISMATCH", 1,
                "UNRESOLVED", 1,
                "MISSING_INTERNAL", 1,
                "DUPLICATE_PROVIDER_ROW", 1,
                "INVALID_ROW", 1));
    assertThat(JsonPath.<Integer>read(report, "$.file.rowCount")).isEqualTo(9);
    String exceptions = ok(get(API + "/exceptions"));
    CONTRACT.assertMatches("Exceptions", exceptions);
    assertThat(JsonPath.<List<String>>read(exceptions, "$.items[*].status"))
        .hasSize(7)
        .containsOnly("OPEN");
    assertThat(exceptions).doesNotContain("HYPERLINK");
    assertThat(
            jdbc.sql("SELECT count(*) FROM settlement_rows WHERE match_status = 'NEW'")
                .query(Integer.class)
                .single())
        .isZero();
    assertThat(meters.get("reconciliation.exceptions.open").gauge().value()).isEqualTo(7);
  }

  @Test
  void largeFileIsComparedInBatches() throws Exception {
    Operation first = known(charge(Outcome.CAPTURED));
    list(first);
    for (int i = 0; i < 2_500; i++) {
      listed("stl_" + i, "sim_big" + i, null, "CAPTURED", 1, "INR", during());
    }
    Operation last = known(charge(Outcome.CAPTURED));
    list(last);

    String report = put("large.csv", file(HOUR, 1));

    assertThat(JsonPath.<Map<String, Integer>>read(report, "$.rows"))
        .isEqualTo(Map.of("MATCHED", 2, "MISSING_INTERNAL", 2_500));
  }

  @Test
  void understandsTheFilesOfTheProvider() throws Exception {
    Instant from = Instant.now().minusSeconds(60);
    UUID id = UUID.randomUUID();
    String content;
    try (var provider =
            new ProviderSimulator(
                0, Files.createTempDirectory("provider").resolve("j"), Duration.ofSeconds(1));
        var http = HttpClient.newHttpClient()) {
      charge(http, provider, id, "tok_test_visa_approved");
      charge(http, provider, UUID.randomUUID(), "tok_test_visa_declined");
      Instant now = Instant.now();
      known(
          new Operation(
              id,
              UUID.randomUUID(),
              Type.CHARGE,
              Outcome.CAPTURED,
              provider.executed(id.toString()).reference(),
              500,
              "INR",
              from,
              now));
      content =
          http.send(
                  HttpRequest.newBuilder(
                          URI.create(
                              provider.baseUrl()
                                  + "/v1/settlements?from="
                                  + from
                                  + "&to="
                                  + now.plusMillis(1)))
                      .build(),
                  BodyHandlers.ofString())
              .body();
    }

    String report = put("provider.csv", content);

    assertThat(JsonPath.<Map<String, Integer>>read(report, "$.rows"))
        .isEqualTo(Map.of("MATCHED", 1));
  }

  // --- Operations the provider does not list ---

  @Test
  void operationIsMissingOnlyOnceFilesCoverAllOfItsTime() throws Exception {
    // Requested in the first hour, completed in the second.
    Operation charge =
        known(
            new Operation(
                UUID.randomUUID(),
                UUID.randomUUID(),
                Type.CHARGE,
                Outcome.CAPTURED,
                "sim_" + UUID.randomUUID(),
                12_550,
                "INR",
                HOUR.plusSeconds(3_500),
                HOUR.plusSeconds(3_700)));

    put("second.csv", file(HOUR.plusSeconds(3_600), 1));
    assertThat(state(charge)).isEqualTo("AWAITING_FILE");
    assertThat(count("reconciliation_exceptions")).isZero();

    put("first.csv", file(HOUR, 1));
    assertThat(state(charge)).isEqualTo("MISSING");
    onlyException("MISSING_PROVIDER");
  }

  @ParameterizedTest
  @CsvSource({"DECLINED", "FAILED"})
  void operationThatMovedNoMoneyIsNotExpected(Outcome outcome) throws Exception {
    Operation charge = known(charge(outcome));

    put("empty.csv", file(HOUR, 1));

    assertThat(state(charge)).isEqualTo("NOT_EXPECTED");
    assertThat(count("reconciliation_exceptions")).isZero();
  }

  @Test
  void lateFileWithTheMissingRowClosesTheException() throws Exception {
    Operation charge = known(charge(Outcome.CAPTURED));
    put("empty.csv", file(HOUR, 1));
    onlyException("MISSING_PROVIDER");

    list(charge);
    put("corrected.csv", file(HOUR, 1));

    assertThat(state(charge)).isEqualTo("MATCHED");
    assertClosedBySystem();
  }

  // --- The order of arrival does not matter ---

  @Test
  void recordThatArrivesAfterTheFileIsMatched() throws Exception {
    Operation charge = charge(Outcome.CAPTURED);
    list(charge);
    put("early.csv", file(HOUR, 1));
    onlyException("MISSING_INTERNAL");

    send(charge, UUID.randomUUID());

    await().until(() -> count("operations") == 1);
    assertThat(state(charge)).isEqualTo("MATCHED");
    assertClosedBySystem();
  }

  @Test
  void recordThatArrivesAfterAFileWithoutItIsMissing() throws Exception {
    put("empty.csv", file(HOUR, 1));

    known(charge(Outcome.CAPTURED));

    onlyException("MISSING_PROVIDER");
  }

  @Test
  void repeatedEventsChangeNothing() {
    Operation charge = charge(Outcome.CAPTURED);
    UUID event = UUID.randomUUID();
    send(charge, event);
    send(charge, event);
    send(charge, UUID.randomUUID());

    Operation marker = charge(Outcome.CAPTURED);
    sendAs(marker, charge.id(), UUID.randomUUID()); // The same key, so it arrives after the others.

    await().until(() -> count("operations") == 2);
    assertThat(state(charge)).isEqualTo("AWAITING_FILE");
  }

  @Test
  void contradictingEventIsSetAside() {
    Operation charge = known(charge(Outcome.CAPTURED));

    send(with(charge, Outcome.FAILED, null), UUID.randomUUID());

    assertThat(
            TestKafka.read(
                "processor.events.v1.reconciliation-service.operations.dlq",
                1,
                m -> id(charge).equals(m.key())))
        .hasSize(1);
  }

  /** Without turns, both sides could miss each other and leave a match unnoticed. */
  @Test
  void filesAndRecordsArrivingTogetherFindEachOther() throws Exception {
    List<Operation> charges = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      Operation charge = charge(Outcome.CAPTURED);
      charges.add(charge);
      list(charge);
    }
    Files.writeString(DIRECTORY.resolve("input/race.csv"), file(HOUR, 1));

    try (var executor = Executors.newFixedThreadPool(4)) {
      var records = charges.stream().map(c -> executor.submit(() -> known(c))).toList();
      imports.importWaiting();
      for (var done : records) {
        done.get();
      }
    }

    assertThat(charges).allSatisfy(c -> assertThat(state(c)).isEqualTo("MATCHED"));
    assertThat(ok(get(API + "/exceptions?status=OPEN"))).isEqualTo("{\"items\":[]}");
  }

  // --- Files that cannot be trusted ---

  @Test
  void truncatedFileIsRejectedWithoutATrace() throws Exception {
    Operation charge = known(charge(Outcome.CAPTURED));
    for (int i = 0; i < 1_500; i++) { // More than one batch is stored before the end is reached.
      listed("stl_" + i, "sim_" + i, null, "CAPTURED", 1, "INR", during());
    }
    String content = file(HOUR, 1);

    put("cut.csv", content.substring(0, content.length() - 10));

    assertThat(count("settlement_rows")).isZero();
    assertThat(state(charge)).isEqualTo("AWAITING_FILE");
    String files = ok(get(API + "/files"));
    CONTRACT.assertMatches("Files", files);
    assertThat(JsonPath.<String>read(files, "$.items[0].status")).isEqualTo("REJECTED");
    assertThat(JsonPath.<String>read(files, "$.items[0].rejection")).contains("incomplete");
    assertThat(names("rejected")).anyMatch(n -> n.endsWith("-cut.csv"));

    put("complete.csv", content);
    assertThat(count("settlement_rows")).isEqualTo(1_500);
  }

  @Test
  void periodMustBeOver() throws Exception {
    put("today.csv", file(Instant.now().minusSeconds(60), 1));

    assertThat(JsonPath.<String>read(ok(get(API + "/files")), "$.items[0].rejection"))
        .isEqualTo("The period has not ended yet.");
  }

  @Test
  void oversizedFileIsRejectedUnreadAndHoldsUpNobody() throws Exception {
    Files.writeString(DIRECTORY.resolve("input/a-huge.csv"), "x".repeat(1_000_001));
    list(known(charge(Outcome.CAPTURED)));

    put("b-fine.csv", file(HOUR, 1));

    assertThat(
            jdbc.sql("SELECT status FROM settlement_files ORDER BY object_name")
                .query(String.class)
                .list())
        .containsExactly("REJECTED", "IMPORTED");
  }

  @Test
  void unfinishedUploadIsLeftAlone() throws Exception {
    Path upload = DIRECTORY.resolve("input/day.csv.part");
    Files.writeString(upload, "settlement,1");

    imports.importWaiting();

    assertThat(upload).exists();
    assertThat(count("settlement_files")).isZero();
    Files.delete(upload);
  }

  // --- Decisions ---

  @ParameterizedTest
  @CsvSource({"CHARGE, CAPTURED", "REFUND, REFUNDED"})
  void listedOperationIsResolvedAsSuccessful(Type type, Outcome success) throws Exception {
    Operation unresolved = known(operation(type, Outcome.UNRESOLVED, null));
    listed("stl_1", "sim_found", id(unresolved), success.name(), 12_550, "INR", during());
    put("day.csv", file(HOUR, 1));
    long exception = onlyException("UNRESOLVED");
    assertProblem(decide(exception, "close", 409), "MUST_BE_RESOLVED");

    String resolving = decide(exception, "resolve", 202);

    CONTRACT.assertMatches("Exception", resolving);
    assertThat(JsonPath.<String>read(resolving, "$.status")).isEqualTo("RESOLVING");
    EventEnvelope command = commands(unresolved, 1).getFirst();
    assertThat(command.eventType()).isEqualTo("processor.resolution.requested");
    assertThat(command.data().path("outcome").asText()).isEqualTo(success.name());
    assertThat(command.data().path("providerReference").asText()).isEqualTo("sim_found");
    assertThat(command.data().path("amountMinor").asLong()).isEqualTo(12_550);

    known(with(unresolved, success, "sim_found")); // The adapter's answer.

    String closed = ok(get(API + "/exceptions/" + exception));
    assertThat(JsonPath.<String>read(closed, "$.status")).isEqualTo("CLOSED");
    assertThat(JsonPath.<String>read(closed, "$.decidedBy")).isEqualTo("finance-analyst");
    assertThat(state(unresolved)).isEqualTo("MATCHED");
  }

  @Test
  void unlistedOperationIsResolvedAsNeverExecuted() throws Exception {
    Operation unresolved = known(charge(Outcome.UNRESOLVED));
    put("empty.csv", file(HOUR, 1));
    long exception = onlyException("MISSING_PROVIDER");

    decide(exception, "resolve", 202);

    var data = commands(unresolved, 1).getFirst().data();
    assertThat(data.path("outcome").asText()).isEqualTo("FAILED");
    assertThat(data.path("providerReference").isNull()).isTrue();
    known(with(unresolved, Outcome.FAILED, null));
    assertThat(state(unresolved)).isEqualTo("NOT_EXPECTED");
    assertThat(ok(get(API + "/exceptions?status=OPEN"))).isEqualTo("{\"items\":[]}");
  }

  /** The customer may have paid, and the row that says so may be the unreadable one. */
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {"broken|INVALID_ROW", "stl_1,sim_1,,CAPTURED,12550,INR,|MISSING_INTERNAL"})
  void absenceProvesNothingWhileRowsAreUnexplained(String row, String category) throws Exception {
    Operation unresolved = known(charge(Outcome.UNRESOLVED));
    rows.add(row.endsWith(",") ? row + during() : row);
    put("day.csv", file(HOUR, 1));
    long missing = exception("MISSING_PROVIDER");

    assertProblem(decide(missing, "resolve", 409), "UNEXPLAINED_ROWS");
    assertThat(commands(unresolved, 0)).isEmpty();

    decide(exception(category), "close", 200);
    decide(missing, "resolve", 202);
  }

  @Test
  void otherDifferencesAreClosedWithANote() throws Exception {
    listed("stl_1", "sim_1", null, "CAPTURED", 5, "INR", during());
    put("day.csv", file(HOUR, 1));
    long exception = onlyException("MISSING_INTERNAL");
    assertProblem(decide(exception, "resolve", 409), "NOTHING_TO_RESOLVE");

    String closed = decide(exception, "close", 200);

    CONTRACT.assertMatches("Exception", closed);
    assertThat(JsonPath.<String>read(closed, "$.note")).isEqualTo("Checked with the provider");
    assertProblem(decide(exception, "close", 409), "ALREADY_CLOSED");
    assertThat(count("exception_decisions")).isEqualTo(1);
    assertThatThrownBy(() -> jdbc.sql("DELETE FROM exception_decisions").update())
        .hasMessageContaining("append-only");
  }

  /** Otherwise a payment with an unknown outcome could stay without one for good. */
  @ParameterizedTest
  @CsvSource({"stl_1", "stl_2"}) // The provider may reuse the row's name or not.
  void correctedRowTakesThePlaceOfAClosedMismatch(String correctedRow) throws Exception {
    Operation unresolved = known(charge(Outcome.UNRESOLVED));
    listed("stl_1", "sim_found", id(unresolved), "CAPTURED", 12_551, "INR", during());
    put("day.csv", file(HOUR, 1));
    long mismatch = onlyException("AMOUNT_MISMATCH");
    rows.clear();
    listed(correctedRow, "sim_found", id(unresolved), "CAPTURED", 12_550, "INR", during());
    put("corrected.csv", file(HOUR, 1));
    long corrected = exception("DUPLICATE_PROVIDER_ROW");

    decide(mismatch, "close", 200);

    assertThat(onlyException("UNRESOLVED")).isEqualTo(corrected);
    decide(corrected, "resolve", 202);
    known(with(unresolved, Outcome.CAPTURED, "sim_found"));
    assertThat(state(unresolved)).isEqualTo("MATCHED");
    assertThat(ok(get(API + "/exceptions?status=OPEN"))).isEqualTo("{\"items\":[]}");
  }

  /** The provider may really have moved the money twice. */
  @Test
  void repeatOfAMatchedRowStaysADuplicateAfterClosing() throws Exception {
    Operation charge = known(charge(Outcome.CAPTURED));
    list(charge);
    listed("stl_2", ref(charge), id(charge), "CAPTURED", 12_550, "INR", during());
    listed("stl_3", ref(charge), id(charge), "CAPTURED", 12_550, "INR", during());
    put("day.csv", file(HOUR, 1));

    decide(exception("DUPLICATE_PROVIDER_ROW"), "close", 200);

    onlyException("DUPLICATE_PROVIDER_ROW");
    assertThat(state(charge)).isEqualTo("MATCHED");
  }

  @Test
  void closedExceptionOpensAgainWhenTheReasonChanges() throws Exception {
    Operation charge = charge(Outcome.CAPTURED);
    listed("stl_1", ref(charge), id(charge), "CAPTURED", 1, "INR", during());
    put("day.csv", file(HOUR, 1));
    long exception = onlyException("MISSING_INTERNAL");
    decide(exception, "close", 200);

    known(charge); // Now we know the operation, but with another amount.

    assertThat(onlyException("AMOUNT_MISMATCH")).isEqualTo(exception);
    assertThat(count("exception_decisions")).isEqualTo(1);
  }

  // --- API ---

  @Test
  void summaryCountsBothSides() throws Exception {
    list(known(charge(Outcome.CAPTURED)));
    listed("stl_1", "sim_1", null, "CAPTURED", 5, "INR", during());
    put("day.csv", file(HOUR, 1));
    Instant later = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
    known(
        new Operation(
            UUID.randomUUID(),
            UUID.randomUUID(),
            Type.CHARGE,
            Outcome.CAPTURED,
            "sim_later",
            1,
            "INR",
            later,
            later));

    String summary = ok(get(API + "/summary"));

    CONTRACT.assertMatches("Summary", summary);
    assertThat(summary)
        .isEqualTo(
            "{\"operations\":{\"AWAITING_FILE\":1,\"MATCHED\":1},"
                + "\"openExceptions\":{\"MISSING_INTERNAL\":1},"
                + "\"oldestAwaitingFile\":\""
                + later
                + "\"}");
    assertThat(meters.get("reconciliation.awaiting.file.seconds").gauge().value())
        .isBetween(59.0, 120.0);
  }

  @Test
  void onlyFinanceAnalystsGetIn() throws Exception {
    var anonymous = mvc.perform(get(API + "/summary")).andReturn().getResponse();
    assertThat(anonymous.getStatus()).isEqualTo(401);
    assertThat(
            mvc.perform(get(API + "/summary").with(httpBasic("finance-analyst", "wrong")))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(401);
  }

  @Test
  void invalidRequestsAreRefused() throws Exception {
    assertThat(call(get(API + "/exceptions?category=NONSENSE")).getStatus()).isEqualTo(400);
    assertThat(call(get(API + "/exceptions?limit=0")).getStatus()).isEqualTo(400);
    assertThat(call(get(API + "/files/" + UUID.randomUUID())).getStatus()).isEqualTo(404);
    assertThat(call(post(API + "/files/" + UUID.randomUUID() + "/reprocess")).getStatus())
        .isEqualTo(404);
    assertThat(call(get(API + "/exceptions/999999")).getStatus()).isEqualTo(404);
    assertThat(
            call(post(API + "/exceptions/1/close")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"note\":\" \"}"))
                .getStatus())
        .isEqualTo(400);
  }

  // --- Helpers ---

  private static Path directory() {
    try {
      return Files.createTempDirectory("reconciliation");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Instant during() {
    return HOUR.plusSeconds(610);
  }

  private static Operation charge(Outcome outcome) {
    return operation(
        Type.CHARGE, outcome, outcome == Outcome.UNRESOLVED ? null : "sim_" + UUID.randomUUID());
  }

  private static Operation operation(Type type, Outcome outcome, String reference) {
    return new Operation(
        UUID.randomUUID(),
        UUID.randomUUID(),
        type,
        outcome,
        reference,
        12_550,
        "INR",
        HOUR.plusSeconds(600),
        HOUR.plusSeconds(620));
  }

  private static Operation with(Operation o, Outcome outcome, String reference) {
    return new Operation(
        o.id(),
        o.paymentId(),
        o.type(),
        outcome,
        reference,
        o.amountMinor(),
        o.currency(),
        o.requestedAt(),
        o.completedAt());
  }

  /** Records the operation as if its event had arrived. */
  private Operation known(Operation operation) {
    matching.operationCompleted(UUID.randomUUID(), operation);
    return operation;
  }

  private void send(Operation operation, UUID eventId) {
    sendAs(operation, operation.id(), eventId);
  }

  /** Sends the published example with other values, so these tests follow the contract. */
  private void sendAs(Operation o, UUID key, UUID eventId) {
    try (var in =
        ReconciliationTest.class.getResourceAsStream(
            "/contracts/events/examples/processor.operation.completed.v1.json")) {
      String event =
          new String(in.readAllBytes(), StandardCharsets.UTF_8)
              .replace("7fda7b91-0e8f-4c0a-b71b-6f9e30d6f116", eventId.toString())
              .replace("c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80", id(o))
              .replace("f91a8e00-7d16-4c93-a4f4-13ec5d13a202", o.paymentId().toString())
              .replace("\"CAPTURED\"", "\"" + o.outcome() + "\"")
              .replace(
                  "\"sim_123\"",
                  o.providerReference() == null ? "null" : "\"" + o.providerReference() + "\"")
              .replace("2026-12-24T12:00:46Z", o.requestedAt().toString())
              .replace(
                  "\"completedAt\": \"2026-12-24T12:00:48Z\"",
                  "\"completedAt\": \"" + o.completedAt() + "\"");
      kafka.send("processor.events.v1", key.toString(), event).join();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void charge(HttpClient http, ProviderSimulator provider, UUID key, String token)
      throws Exception {
    String body =
        "{\"amountMinor\":500,\"currency\":\"INR\",\"paymentMethodToken\":\"" + token + "\"}";
    http.send(
        HttpRequest.newBuilder(URI.create(provider.baseUrl() + "/v1/charges"))
            .header("Idempotency-Key", key.toString())
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build(),
        BodyHandlers.discarding());
  }

  /** Adds a correct row for the operation to the next file. */
  private void list(Operation o) {
    listed(
        "stl_" + o.id(),
        ref(o),
        id(o),
        o.outcome().name(),
        o.amountMinor(),
        o.currency(),
        o.completedAt());
  }

  private void listed(
      String row,
      String theirs,
      String ours,
      String status,
      long amount,
      String currency,
      Instant at) {
    rows.add(
        String.join(
            ",",
            row,
            theirs,
            ours == null ? "" : ours,
            status,
            Long.toString(amount),
            currency,
            at.toString()));
  }

  private String file(Instant from, int hours) {
    return "settlement,1,simulator,%s,%s%n".formatted(from, from.plus(hours, ChronoUnit.HOURS))
        + "row_reference,provider_reference,operation_id,status,amount_minor,currency,occurred_at\n"
        + String.join("", rows.stream().map(r -> r + "\n").toList())
        + "end,"
        + rows.size()
        + "\n";
  }

  /** Imports a file and returns the report about the newest one. */
  private String put(String name, String content) throws Exception {
    Files.writeString(DIRECTORY.resolve("input").resolve(name), content);
    imports.importWaiting();
    UUID newest =
        jdbc.sql("SELECT id FROM settlement_files ORDER BY id DESC LIMIT 1")
            .query(UUID.class)
            .single();
    return ok(get(API + "/files/" + newest));
  }

  private static String fileId(String report) {
    return JsonPath.read(report, "$.file.fileId");
  }

  private static List<String> names(String directory) throws IOException {
    try (var files = Files.list(DIRECTORY.resolve(directory))) {
      return files.map(f -> f.getFileName().toString()).toList();
    }
  }

  private static String id(Operation operation) {
    return operation.id().toString();
  }

  private static String ref(Operation operation) {
    return operation.providerReference();
  }

  private int count(String table) {
    return jdbc.sql("SELECT count(*) FROM " + table).query(Integer.class).single();
  }

  /** All that reconciliation knows, to notice any change. */
  private String everything() {
    return List.of("settlement_files", "settlement_rows", "operations", "reconciliation_exceptions")
        .stream()
        .map(t -> jdbc.sql("SELECT t::text FROM " + t + " t ORDER BY 1").query(String.class).list())
        .toList()
        .toString();
  }

  private String state(Operation operation) {
    return jdbc.sql("SELECT state FROM operations WHERE id = :id")
        .param("id", operation.id())
        .query(String.class)
        .single();
  }

  /** The ID of the only exception that is not closed, which must be of this category. */
  private long onlyException(String category) throws Exception {
    String open = ok(get(API + "/exceptions?status=OPEN"));
    assertThat(JsonPath.<List<String>>read(open, "$.items[*].category")).containsExactly(category);
    return exception(category);
  }

  private long exception(String category) throws Exception {
    String found = ok(get(API + "/exceptions?status=OPEN&category=" + category));
    return JsonPath.<Integer>read(found, "$.items[0].exceptionId");
  }

  private void assertClosedBySystem() throws Exception {
    String all = ok(get(API + "/exceptions"));
    assertThat(JsonPath.<List<String>>read(all, "$.items[*].status")).containsOnly("CLOSED");
    assertThat(JsonPath.<List<String>>read(all, "$.items[*].decidedBy")).containsOnly("system");
  }

  private String decide(long exception, String decision, int expectedStatus) throws Exception {
    var response =
        call(
            post(API + "/exceptions/" + exception + "/" + decision)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"note\":\"Checked with the provider\"}"));
    assertThat(response.getStatus()).isEqualTo(expectedStatus);
    return response.getContentAsString();
  }

  private static void assertProblem(String body, String code) {
    CONTRACT.assertMatches("Problem", body);
    assertThat(JsonPath.<String>read(body, "$.code")).isEqualTo(code);
  }

  private List<EventEnvelope> commands(Operation operation, int expected) {
    return TestKafka.read("processor.commands.v1", expected, m -> id(operation).equals(m.key()))
        .stream()
        .map(m -> codec.read(m.value()))
        .peek(e -> codec.data(e, com.fasterxml.jackson.databind.JsonNode.class))
        .toList();
  }

  private String ok(MockHttpServletRequestBuilder request) throws Exception {
    var response = call(request);
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
    return response.getContentAsString();
  }

  private MockHttpServletResponse call(MockHttpServletRequestBuilder request) throws Exception {
    return mvc.perform(request.with(httpBasic("finance-analyst", PASSWORD)))
        .andReturn()
        .getResponse();
  }
}
