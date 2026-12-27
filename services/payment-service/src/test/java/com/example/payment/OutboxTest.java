package com.example.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.example.platform.messaging.EventCodec;
import com.example.platform.messaging.Outbox;
import com.example.platform.messaging.OutboxProperties;
import com.example.platform.messaging.OutboxRelay;
import com.example.platform.messaging.OutboxStore;
import com.example.platform.test.MerchantServiceStub;
import com.example.platform.test.MerchantServiceStub.Merchant;
import com.example.platform.test.TestDatabase;
import com.example.platform.test.TestKafka;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.propagation.Propagator;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/** The scheduled relay is off here, so each test decides when publishing happens. */
@SpringBootTest(properties = {"management.server.port=", "LOG_FORMAT="})
@AutoConfigureMockMvc
@AutoConfigureObservability
class OutboxTest {

  private static final MerchantServiceStub MERCHANTS = new MerchantServiceStub();
  private static final String TOPIC = "payment.events.v1";
  private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  @Autowired private MockMvc mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transactions;
  @Autowired private Outbox outbox;
  @Autowired private OutboxRelay relay;
  @Autowired private OutboxProperties properties;
  @Autowired private EventCodec codec;
  @Autowired private Propagator propagator;
  @Autowired private MeterRegistry meters;
  @Autowired private KafkaTemplate<String, String> kafka;

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "payment_outbox_test");
    registry.add("MERCHANT_SERVICE_URL", MERCHANTS::baseUrl);
    registry.add("PAYMENT_SERVICE_PASSWORD", () -> "test-only-password");
    registry.add("KAFKA_BOOTSTRAP_SERVERS", TestKafka::bootstrapServers);
    registry.add("OUTBOX_POLL_INTERVAL", () -> "1h");
    registry.add("SAGA_POLL_INTERVAL", () -> "1h");
    // Its listener would take answers meant for SagaTest, which shares this Kafka.
    registry.add("spring.kafka.listener.auto-startup", () -> "false");
  }

  @BeforeEach
  void emptyOutbox() {
    jdbc.sql("DELETE FROM outbox_events").update();
  }

  // --- Exit criterion: the DB commit and the event intent are atomic ---

  @Test
  void acceptedPaymentPublishesOneEventThatContinuesTheRequestsTrace() throws Exception {
    Merchant merchant = MERCHANTS.merchant(1_000, 1_000);
    assertThat(create(merchant, "k1", 125).getStatus()).isEqualTo(202);
    assertThat(create(merchant, "k1", 125).getHeader("Idempotency-Replayed")).isEqualTo("true");
    String key = onlyKey();
    assertThat(unpublished()).as("nothing is published within the request").isEqualTo(2);

    assertThat(relay.publishBatch()).as("the event and the risk request").isEqualTo(2);

    assertThat(unpublished()).isZero();
    var message = published(1, key).getFirst();
    var event = codec.read(message.value());
    assertThat(event.eventType()).isEqualTo("payment.created");
    assertThat(event.aggregateId()).hasToString(key);
    assertThat(event.correlationId()).isEqualTo("corr-outbox");
    assertThat(event.traceparent()).contains(TRACE_ID);
    assertThat(
            new String(message.headers().lastHeader("traceparent").value(), StandardCharsets.UTF_8))
        .contains(TRACE_ID)
        .isNotEqualTo(event.traceparent());
    var data = codec.data(event, JsonNode.class);
    assertThat(data.path("merchantId").asText()).isEqualTo(merchant.id().toString());
    assertThat(data.path("amountMinor").asLong()).isEqualTo(125);
    assertThat(message.value()).doesNotContain("tok_test").doesNotContain("ORDER-");
  }

  @Test
  void rejectedPaymentLeavesNoEvent() throws Exception {
    Merchant merchant = MERCHANTS.merchant(100, 150);
    create(merchant, "k1", 100);

    // The daily limit is checked after the event is recorded, so this proves the rollback.
    long before = unpublished();
    assertThat(create(merchant, "k2", 100).getStatus()).isEqualTo(422);

    assertThat(unpublished()).isEqualTo(before);
  }

  @Test
  void eventCannotBeRecordedOutsideATransaction() {
    assertThatThrownBy(() -> outbox.append(event(UUID.randomUUID(), 0)))
        .isInstanceOf(IllegalTransactionStateException.class);
    assertThat(unpublished()).isZero();
  }

  // --- Exit criterion: the crash window produces a duplicate, never a loss ---

  @Test
  void crashBetweenAcknowledgementAndUpdateRepublishesTheSameEvent() {
    UUID payment = UUID.randomUUID();
    append(event(payment, 0));
    var crashing =
        relay(
            kafka,
            new OutboxStore(jdbc) {
              @Override
              public void markPublished(Collection<UUID> ids) {
                throw new IllegalStateException("simulated crash");
              }
            });

    assertThatThrownBy(crashing::publishBatch).hasMessage("simulated crash");
    assertThat(relay.publishBatch()).as("the dead relay's lease still holds").isZero();
    expireLeases();
    assertThat(relay.publishBatch()).isEqualTo(1);

    var messages = published(2, payment.toString());
    assertThat(messages).hasSize(2);
    assertThat(messages.stream().map(m -> codec.read(m.value()).eventId()).distinct()).hasSize(1);
    assertThat(unpublished()).isZero();
  }

  @Test
  void brokerOutageDelaysEventsButLosesNone() {
    List<UUID> payments = Stream.generate(UUID::randomUUID).limit(3).toList();
    payments.forEach(id -> append(event(id, 0)));
    var settings = new HashMap<>(kafka.getProducerFactory().getConfigurationProperties());
    settings.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:1");
    settings.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, 300);
    var unreachable = new DefaultKafkaProducerFactory<String, String>(settings);

    assertThat(relay(new KafkaTemplate<>(unreachable), new OutboxStore(jdbc)).publishBatch())
        .isZero();
    unreachable.destroy();

    assertThat(unpublished()).isEqualTo(3);
    assertThat(
            jdbc.sql("SELECT publish_attempts FROM outbox_events ORDER BY sequence")
                .query(Integer.class)
                .list())
        .as("only the first event waited for the broker")
        .containsExactly(1, 0, 0);
    assertThat(
            jdbc.sql("SELECT last_error FROM outbox_events ORDER BY sequence LIMIT 1")
                .query(String.class)
                .single())
        .contains("TimeoutException");

    expireLeases();
    assertThat(relay.publishBatch()).isEqualTo(3);
    assertThat(published(3, payments.stream().map(UUID::toString).toArray(String[]::new)))
        .hasSize(3);
  }

  // --- Ordering ---

  @Test
  void concurrentRelaysPublishEachEventOnceAndInOrderPerPayment() throws Exception {
    List<UUID> payments = Stream.generate(UUID::randomUUID).limit(5).toList();
    for (int version = 0; version < 8; version++) {
      for (UUID payment : payments) {
        append(event(payment, version));
      }
    }

    Callable<Void> drain =
        () -> {
          while (unpublished() > 0) {
            relay.publishBatch();
          }
          return null;
        };
    try (var executor = Executors.newFixedThreadPool(4)) {
      for (var done : executor.invokeAll(List.of(drain, drain, drain, drain))) {
        done.get();
      }
    }

    Map<String, List<Long>> versions = new HashMap<>();
    published(40, payments.stream().map(UUID::toString).toArray(String[]::new))
        .forEach(
            m ->
                versions
                    .computeIfAbsent(m.key(), k -> new ArrayList<>())
                    .add(codec.read(m.value()).aggregateVersion()));
    assertThat(versions).hasSize(5);
    assertThat(versions.values())
        .allSatisfy(
            v -> assertThat(v).isEqualTo(IntStream.range(0, 8).mapToObj(i -> (long) i).toList()));
  }

  @Test
  void backlogIsVisibleInMetrics() {
    append(event(UUID.randomUUID(), 0));
    jdbc.sql("UPDATE outbox_events SET created_at = now() - interval '90 seconds'").update();

    assertThat(meters.get("outbox.unpublished").gauge().value()).isEqualTo(1);
    assertThat(meters.get("outbox.oldest.age").gauge().value()).isBetween(90.0, 120.0);
  }

  // --- Helpers ---

  private MockHttpServletResponse create(Merchant merchant, String key, long amount)
      throws Exception {
    return mvc.perform(
            post("/api/v1/payments")
                .header("Authorization", "ApiKey " + merchant.apiKey())
                .header("Idempotency-Key", key)
                .header("X-Correlation-Id", "corr-outbox")
                .header("traceparent", "00-" + TRACE_ID + "-00f067aa0ba902b7-01")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    """
                    {"merchantReference":"ORDER-%s","amount":%d,"currency":"INR",
                     "paymentMethodToken":"tok_test_visa_approved","captureMode":"AUTOMATIC"}
                    """
                        .formatted(key, amount)))
        .andReturn()
        .getResponse();
  }

  private OutboxRelay relay(KafkaTemplate<String, String> template, OutboxStore store) {
    return new OutboxRelay(store, template, propagator, properties, meters);
  }

  private void append(Outbox.Event event) {
    transactions.executeWithoutResult(status -> outbox.append(event));
  }

  private static Outbox.Event event(UUID payment, long version) {
    var data =
        Map.of(
            "paymentId",
            payment,
            "merchantId",
            UUID.randomUUID(),
            "amountMinor",
            100,
            "currency",
            "INR",
            "captureMode",
            "AUTOMATIC");
    return new Outbox.Event(
        TOPIC, "payment.created", 1, "Payment", payment, version, null, Instant.now(), data);
  }

  private void expireLeases() {
    jdbc.sql("UPDATE outbox_events SET claimed_until = now() - interval '1 second'").update();
  }

  private long unpublished() {
    return jdbc.sql("SELECT count(*) FROM outbox_events WHERE published_at IS NULL")
        .query(Long.class)
        .single();
  }

  private String onlyKey() {
    return jdbc.sql("SELECT DISTINCT partition_key FROM outbox_events")
        .query(String.class)
        .single();
  }

  private static List<ConsumerRecord<String, String>> published(int expected, String... keys) {
    return TestKafka.read(TOPIC, expected, m -> List.of(keys).contains(m.key()));
  }
}
