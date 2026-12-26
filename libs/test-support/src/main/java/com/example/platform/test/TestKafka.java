package com.example.platform.test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.Predicate;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.kafka.test.EmbeddedKafkaKraftBroker;

/** One real Kafka broker per test JVM, with exactly the topics listed in the contracts. */
public final class TestKafka {

  private static final EmbeddedKafkaKraftBroker BROKER = start();

  private TestKafka() {}

  public static String bootstrapServers() {
    return BROKER.getBrokersAsString();
  }

  /**
   * Reads a topic from the beginning until enough matching messages have arrived, then a little
   * longer so that unexpected extras show up too.
   */
  public static List<ConsumerRecord<String, String>> read(
      String topic, int expected, Predicate<ConsumerRecord<String, String>> matching) {
    Map<String, Object> settings =
        Map.of(
            "bootstrap.servers",
            bootstrapServers(),
            "group.id",
            "test-" + UUID.randomUUID(),
            "auto.offset.reset",
            "earliest",
            "enable.auto.commit",
            "false");
    List<ConsumerRecord<String, String>> found = new ArrayList<>();
    try (var consumer =
        new KafkaConsumer<>(settings, new StringDeserializer(), new StringDeserializer())) {
      consumer.subscribe(List.of(topic));
      long giveUp = System.nanoTime() + Duration.ofSeconds(15).toNanos();
      long quietUntil = Long.MAX_VALUE;
      while (System.nanoTime() < Math.min(giveUp, quietUntil)) {
        for (var message : consumer.poll(Duration.ofMillis(100))) {
          if (matching.test(message)) {
            found.add(message);
          }
        }
        if (quietUntil == Long.MAX_VALUE
            && found.size() >= expected
            && !consumer.assignment().isEmpty()) {
          quietUntil = System.nanoTime() + Duration.ofMillis(500).toNanos();
        }
      }
    }
    return found;
  }

  private static EmbeddedKafkaKraftBroker start() {
    var topics = new Properties();
    Path file =
        Path.of(
            System.getProperty("contracts.dir", "../../contracts"), "events", "topics.properties");
    try (var reader = Files.newBufferedReader(file)) {
      topics.load(reader);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    var broker = new EmbeddedKafkaKraftBroker(1, 1);
    broker.brokerProperty("auto.create.topics.enable", "false");
    broker.brokerProperty("group.initial.rebalance.delay.ms", "0");
    // Windows reserves the full size of every index file and cannot delete them afterwards. With
    // Kafka's defaults, each test run would leave over 1 GB in the temporary directory.
    broker.brokerProperty("log.index.size.max.bytes", "65536");
    broker.brokerProperty("offsets.topic.num.partitions", "1");
    broker.afterPropertiesSet();
    broker.addTopics(
        topics.stringPropertyNames().stream()
            .map(name -> new NewTopic(name, Integer.parseInt(topics.getProperty(name)), (short) 1))
            .toArray(NewTopic[]::new));
    return broker;
  }
}
