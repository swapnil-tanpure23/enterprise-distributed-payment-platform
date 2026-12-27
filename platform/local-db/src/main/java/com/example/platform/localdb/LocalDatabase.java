package com.example.platform.localdb;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Runs a real PostgreSQL on localhost with one database and one owner per service, for machines
 * without Docker. Data stays in the given directory between runs.
 *
 * <p>Stops when the stop file appears. Windows cannot ask a background process to exit cleanly, and
 * killing this one would leave PostgreSQL running.
 */
public final class LocalDatabase {

  private LocalDatabase() {}

  public static void main(String[] args) throws Exception {
    Path dataDirectory = Path.of(required("LOCAL_DB_DATA_DIR")).toAbsolutePath();
    Path stopFile = Path.of(required("LOCAL_DB_STOP_FILE")).toAbsolutePath();
    Files.deleteIfExists(stopFile);
    int port = Integer.parseInt(required("LOCAL_DB_PORT"));
    EmbeddedPostgres server =
        EmbeddedPostgres.builder()
            .setPort(port)
            .setDataDirectory(dataDirectory)
            .setCleanDataDirectory(false)
            .start();
    Runtime.getRuntime().addShutdownHook(new Thread(() -> close(server)));
    try (Connection connection = server.getPostgresDatabase().getConnection()) {
      createOwnedDatabase(connection, "merchant", required("MERCHANT_DB_PASSWORD"));
      createOwnedDatabase(connection, "payment", required("PAYMENT_DB_PASSWORD"));
      createOwnedDatabase(connection, "risk", required("RISK_DB_PASSWORD"));
      createOwnedDatabase(connection, "processor", required("PROCESSOR_DB_PASSWORD"));
      createOwnedDatabase(connection, "ledger", required("LEDGER_DB_PASSWORD"));
      createOwnedDatabase(connection, "notification", required("NOTIFICATION_DB_PASSWORD"));
      createOwnedDatabase(connection, "reconciliation", required("RECONCILIATION_DB_PASSWORD"));
    }
    System.out.println("Local PostgreSQL is ready on port " + port);
    while (!Files.exists(stopFile)) {
      Thread.sleep(250);
    }
    Files.delete(stopFile);
  }

  private static void createOwnedDatabase(Connection connection, String name, String password)
      throws SQLException {
    if (!password.matches("[A-Za-z0-9]+")) {
      throw new IllegalArgumentException("Local passwords must be alphanumeric");
    }
    try (Statement statement = connection.createStatement()) {
      if (!exists(statement, "SELECT 1 FROM pg_roles WHERE rolname = '" + name + "'")) {
        statement.execute("CREATE ROLE " + name + " LOGIN");
      }
      statement.execute("ALTER ROLE " + name + " PASSWORD '" + password + "'");
      if (!exists(statement, "SELECT 1 FROM pg_database WHERE datname = '" + name + "'")) {
        statement.execute("CREATE DATABASE " + name + " OWNER " + name);
        statement.execute("REVOKE CONNECT ON DATABASE " + name + " FROM PUBLIC");
      }
    }
  }

  private static boolean exists(Statement statement, String query) throws SQLException {
    try (var rows = statement.executeQuery(query)) {
      return rows.next();
    }
  }

  private static String required(String variable) {
    String value = System.getenv(variable);
    if (value == null || value.isBlank()) {
      throw new IllegalStateException(variable + " is not set");
    }
    return value;
  }

  private static void close(EmbeddedPostgres server) {
    try {
      server.close();
    } catch (java.io.IOException e) {
      System.err.println("PostgreSQL did not stop cleanly: " + e.getMessage());
    }
  }
}
