package com.example.platform.test;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import org.springframework.test.context.DynamicPropertyRegistry;

/**
 * One real PostgreSQL server per test JVM. Services connect as an ordinary database owner, as they
 * do in every other environment, so tests cannot pass because of superuser rights.
 */
public final class TestDatabase {

  private static final String OWNER = "service_owner";
  private static final EmbeddedPostgres SERVER = start();

  private TestDatabase() {}

  /** Creates a database if needed and points the Spring datasource at it. */
  public static synchronized void register(DynamicPropertyRegistry registry, String database) {
    try (Connection connection = SERVER.getPostgresDatabase().getConnection();
        Statement statement = connection.createStatement();
        var existing =
            statement.executeQuery(
                "SELECT 1 FROM pg_database WHERE datname = '" + database + "'")) {
      if (!existing.next()) {
        statement.execute("CREATE DATABASE " + database + " OWNER " + OWNER);
      }
    } catch (SQLException e) {
      throw new IllegalStateException("Cannot create test database " + database, e);
    }
    registry.add("spring.datasource.url", () -> SERVER.getJdbcUrl(OWNER, database));
    registry.add("spring.datasource.username", () -> OWNER);
    registry.add("spring.datasource.password", () -> "unused-trust-auth");
  }

  private static EmbeddedPostgres start() {
    try {
      EmbeddedPostgres server = EmbeddedPostgres.builder().start();
      try (Connection connection = server.getPostgresDatabase().getConnection();
          Statement statement = connection.createStatement()) {
        statement.execute("CREATE ROLE " + OWNER + " LOGIN NOSUPERUSER");
      }
      return server;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
