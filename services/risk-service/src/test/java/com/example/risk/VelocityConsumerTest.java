package com.example.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;

import com.example.platform.kernel.CorrelationId;
import com.example.platform.test.TestDatabase;
import com.example.platform.test.TestKafka;
import com.example.risk.domain.model.AcceptedPayment;
import com.example.risk.domain.port.VelocityBuckets;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(
    properties = {
      "LOG_FORMAT=",
      "app.consumer.retry.initial-interval=50ms",
      "app.consumer.retry.max-interval=100ms",
      "app.consumer.retry.max-retries=2"
    })
@AutoConfigureObservability
class VelocityConsumerTest {

  private static final String TOPIC = "payment.events.v1";
  private static final String GROUP = "risk-service.velocity";
  private static final String DEAD_LETTERS = TOPIC + "." + GROUP + ".dlq";
  private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";

  @Autowired private KafkaTemplate<String, String> kafka;
  @Autowired private KafkaListenerEndpointRegistry listeners;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transactions;
  @Autowired private Tracer tracer;
  @MockitoSpyBean private VelocityBuckets buckets;

  @DynamicPropertySource
  static void configure(DynamicPropertyRegistry registry) {
    TestDatabase.register(registry, "risk_test");
    registry.add("KAFKA_BOOTSTRAP_SERVERS", TestKafka::bootstrapServers);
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

  // --- Exit criterion: duplicates are harmless ---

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
        .when(buckets)
        .add(paymentOf(merchant));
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
        .when(buckets)
        .add(paymentOf(broken));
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
    send(event(eventId, merchant).replace("payment.created", "payment.archived"));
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
        .when(buckets)
        .add(paymentOf(merchant));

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

  private static String event(UUID eventId, UUID merchant, String occurredAt) {
    try (var in =
        VelocityConsumerTest.class.getResourceAsStream(
            "/contracts/events/examples/payment.created.v1.json")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8)
          .replace("7fda7b91-0e8f-4c0a-b71b-6f9e30d6f101", eventId.toString())
          .replace("2e5c1f0a-93b7-4d0e-8a55-0d7c6f1b9e34", merchant.toString())
          .replace("2026-12-24T12:00:42Z", occurredAt);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static AcceptedPayment paymentOf(UUID merchant) {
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
