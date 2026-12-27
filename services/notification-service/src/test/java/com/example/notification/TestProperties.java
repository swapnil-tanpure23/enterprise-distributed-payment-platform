package com.example.notification;

import com.example.notification.application.WebhookProperties;
import java.time.Duration;
import java.util.Base64;

/** Settings for tests that need no Spring context. */
public final class TestProperties {

  private TestProperties() {}

  public static WebhookProperties withKey(byte[] key) {
    return new WebhookProperties(
        Base64.getEncoder().encodeToString(key),
        false,
        5,
        Duration.ofSeconds(10),
        Duration.ofHours(24),
        Duration.ofSeconds(1),
        4,
        2,
        Duration.ofMillis(500),
        Duration.ofSeconds(1),
        Duration.ofSeconds(5),
        3,
        Duration.ofSeconds(1),
        Duration.ofSeconds(1));
  }
}
