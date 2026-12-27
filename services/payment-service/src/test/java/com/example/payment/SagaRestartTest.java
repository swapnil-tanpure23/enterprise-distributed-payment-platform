package com.example.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.platform.kernel.PublicId;
import com.example.platform.test.MerchantServiceStub;
import com.example.platform.test.MerchantServiceStub.Merchant;
import com.example.platform.test.TestDatabase;
import com.example.platform.test.TestKafka;
import com.jayway.jsonpath.JsonPath;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.client.RestClient;

/** Exit criterion: a restarted Payment Service carries on from the database. */
class SagaRestartTest {

  private static final MerchantServiceStub MERCHANTS = new MerchantServiceStub();

  private final Merchant merchant = MERCHANTS.merchant(1_000_000, 10_000_000);

  @Test
  void restartedServiceFinishesWhatTheOldOneStarted() {
    UUID answeredWhileDown;
    UUID answerLost;
    UUID operation;
    try (var before = start("30s")) {
      answeredWhileDown = create(before);
      answerLost = create(before);
      send("risk.events.v1", answerLost, "risk.evaluation.completed", answerLost, null);
      awaitStatus(before, answerLost, "PENDING_PROCESSOR");
      operation = operation(before, answerLost);
    }

    send("risk.events.v1", answeredWhileDown, "risk.evaluation.completed", answeredWhileDown, null);

    try (var after = start("1s")) {
      awaitStatus(after, answeredWhileDown, "PENDING_PROCESSOR");
      after
          .getBean(JdbcClient.class)
          .sql("UPDATE payment_sagas SET next_request_at = now() WHERE payment_id = :id")
          .param("id", answerLost)
          .update();
      var requests =
          TestKafka.read("processor.commands.v1", 2, m -> operation.toString().equals(m.key()));
      assertThat(requests).as("asked again, for the same operation").hasSizeGreaterThan(1);

      send(
          "processor.events.v1", operation, "processor.operation.completed", answerLost, operation);
      UUID other = operation(after, answeredWhileDown);
      send("processor.events.v1", other, "processor.operation.completed", answeredWhileDown, other);
      awaitStatus(after, answerLost, "CAPTURED");
      awaitStatus(after, answeredWhileDown, "CAPTURED");
    }
  }

  private static ConfigurableApplicationContext start(String responseTimeout) {
    List<String> settings =
        new ArrayList<>(
            List.of(
                "--server.port=0",
                "--management.server.port=",
                "--LOG_FORMAT=",
                "--MERCHANT_SERVICE_URL=" + MERCHANTS.baseUrl(),
                "--PAYMENT_SERVICE_PASSWORD=test-only-password",
                "--KAFKA_BOOTSTRAP_SERVERS=" + TestKafka.bootstrapServers(),
                "--OUTBOX_POLL_INTERVAL=50ms",
                "--SAGA_POLL_INTERVAL=200ms",
                "--SAGA_RESPONSE_TIMEOUT=" + responseTimeout));
    TestDatabase.register(
        (name, value) -> settings.add("--" + name + "=" + value.get()), "payment_restart_test");
    return new SpringApplicationBuilder(PaymentApplication.class)
        .run(settings.toArray(String[]::new));
  }

  private UUID create(ConfigurableApplicationContext service) {
    String reference = UUID.randomUUID().toString();
    String body =
        RestClient.create(
                "http://localhost:" + service.getEnvironment().getProperty("local.server.port"))
            .post()
            .uri("/api/v1/payments")
            .header("Authorization", "ApiKey " + merchant.apiKey())
            .header("Idempotency-Key", reference)
            .contentType(MediaType.APPLICATION_JSON)
            .body(
                Map.of(
                    "merchantReference", reference,
                    "amount", 100,
                    "currency", "INR",
                    "paymentMethodToken", "tok_test_visa_approved",
                    "captureMode", "AUTOMATIC"))
            .retrieve()
            .body(String.class);
    return PublicId.PAYMENT.decode(JsonPath.read(body, "$.paymentId")).orElseThrow();
  }

  private static void send(String topic, UUID key, String type, UUID payment, UUID operation) {
    String event;
    try (var in =
        SagaRestartTest.class.getResourceAsStream(
            "/contracts/events/examples/" + type + ".v1.json")) {
      event =
          new String(in.readAllBytes(), StandardCharsets.UTF_8)
              .replaceFirst(
                  "7fda7b91-0e8f-4c0a-b71b-6f9e30d6f1\\d\\d", UUID.randomUUID().toString())
              .replace("f91a8e00-7d16-4c93-a4f4-13ec5d13a202", payment.toString())
              .replace("c1b0a5a2-5c0e-4a58-9a5e-3f4c5d6e7f80", String.valueOf(operation));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    Map<String, Object> settings = Map.of("bootstrap.servers", TestKafka.bootstrapServers());
    try (var producer =
        new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer())) {
      producer.send(new ProducerRecord<>(topic, key.toString(), event));
    }
  }

  private static void awaitStatus(
      ConfigurableApplicationContext service, UUID payment, String expected) {
    await()
        .atMost(Duration.ofSeconds(20))
        .untilAsserted(
            () ->
                assertThat(
                        service
                            .getBean(JdbcClient.class)
                            .sql("SELECT status FROM payments WHERE id = :id")
                            .param("id", payment)
                            .query(String.class)
                            .single())
                    .isEqualTo(expected));
  }

  private static UUID operation(ConfigurableApplicationContext service, UUID payment) {
    return service
        .getBean(JdbcClient.class)
        .sql("SELECT operation_id FROM payment_sagas WHERE payment_id = :id")
        .param("id", payment)
        .query(UUID.class)
        .single();
  }
}
