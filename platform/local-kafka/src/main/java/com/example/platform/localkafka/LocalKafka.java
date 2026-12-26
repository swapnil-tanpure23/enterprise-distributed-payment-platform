package com.example.platform.localkafka;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import java.util.stream.Collectors;
import kafka.server.KafkaConfig;
import kafka.server.KafkaRaftServer;
import kafka.tools.StorageTool;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.utils.Time;

/**
 * Runs a single Kafka broker on localhost and creates the topics listed in the contracts, for
 * machines without Docker. Messages stay in the given directory between runs.
 *
 * <p>Stops when the stop file appears, because Windows cannot ask a background process to exit
 * cleanly.
 */
public final class LocalKafka {

  private static final String CLUSTER_ID = "bG9jYWwta2Fma2EtZGV2MQ";

  private LocalKafka() {}

  public static void main(String[] args) throws Exception {
    Path directory = Path.of(required("LOCAL_KAFKA_DATA_DIR")).toAbsolutePath();
    Path stopFile = Path.of(required("LOCAL_KAFKA_STOP_FILE")).toAbsolutePath();
    int port = Integer.parseInt(required("LOCAL_KAFKA_PORT"));
    Files.deleteIfExists(stopFile);
    Files.createDirectories(directory);

    Properties settings = settings(directory.resolve("data"), port);
    format(directory, settings);
    var server = new KafkaRaftServer(KafkaConfig.fromProps(settings), Time.SYSTEM);
    server.startup();
    createTopics(port, Path.of(required("LOCAL_KAFKA_TOPICS_FILE")));
    System.out.println("Local Kafka is ready on port " + port);

    while (!Files.exists(stopFile)) {
      Thread.sleep(250);
    }
    Files.delete(stopFile);
    server.shutdown();
    server.awaitShutdown();
  }

  private static Properties settings(Path data, int port) {
    int controllerPort = port + 1;
    var settings = new Properties();
    settings.putAll(
        Map.ofEntries(
            Map.entry("process.roles", "broker,controller"),
            Map.entry("node.id", "1"),
            Map.entry("controller.quorum.voters", "1@127.0.0.1:" + controllerPort),
            Map.entry("controller.listener.names", "CONTROLLER"),
            Map.entry(
                "listeners",
                "PLAINTEXT://127.0.0.1:" + port + ",CONTROLLER://127.0.0.1:" + controllerPort),
            Map.entry("advertised.listeners", "PLAINTEXT://127.0.0.1:" + port),
            Map.entry("listener.security.protocol.map", "PLAINTEXT:PLAINTEXT,CONTROLLER:PLAINTEXT"),
            Map.entry("log.dirs", data.toString().replace('\\', '/')),
            Map.entry("auto.create.topics.enable", "false"),
            Map.entry("offsets.topic.replication.factor", "1"),
            Map.entry("offsets.topic.num.partitions", "1"),
            Map.entry("group.initial.rebalance.delay.ms", "0"),
            // Kafka on Windows cannot delete or rename log files that are open, so nothing is
            // cleaned up. Delete the data directory to start afresh.
            Map.entry("log.cleaner.enable", "false"),
            Map.entry("log.retention.ms", "-1")));
    return settings;
  }

  private static void format(Path directory, Properties settings) throws IOException {
    Path file = directory.resolve("server.properties");
    try (var writer = Files.newBufferedWriter(file)) {
      settings.store(writer, null);
    }
    String[] command = {
      "format", "--ignore-formatted", "--cluster-id", CLUSTER_ID, "--config", file.toString()
    };
    int status = StorageTool.execute(command, new PrintStream(System.out, true));
    if (status != 0) {
      throw new IllegalStateException("Formatting the Kafka storage failed");
    }
  }

  private static void createTopics(int port, Path file) throws Exception {
    var topics = new Properties();
    try (var reader = Files.newBufferedReader(file)) {
      topics.load(reader);
    }
    try (Admin admin = Admin.create(Map.of("bootstrap.servers", "127.0.0.1:" + port))) {
      var existing = admin.listTopics().names().get();
      admin
          .createTopics(
              topics.stringPropertyNames().stream()
                  .filter(name -> !existing.contains(name))
                  .map(
                      name ->
                          new NewTopic(name, Integer.parseInt(topics.getProperty(name)), (short) 1))
                  .collect(Collectors.toList()))
          .all()
          .get();
    }
  }

  private static String required(String variable) {
    String value = System.getenv(variable);
    if (value == null || value.isBlank()) {
      throw new IllegalStateException(variable + " is not set");
    }
    return value;
  }
}
