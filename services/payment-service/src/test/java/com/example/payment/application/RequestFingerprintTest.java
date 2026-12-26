package com.example.payment.application;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RequestFingerprintTest {

  private static final String BASE = RequestFingerprint.of("create", "ORDER-1", 100L, null);

  @Test
  void isStableSha256() {
    assertThat(RequestFingerprint.of("create", "ORDER-1", 100L, null)).isEqualTo(BASE);
    assertThat(BASE).matches("[0-9a-f]{64}");
  }

  @Test
  void changesWithAnyParameterOrTheOperation() {
    assertThat(RequestFingerprint.of("create", "ORDER-1", 101L, null)).isNotEqualTo(BASE);
    assertThat(RequestFingerprint.of("cancel", "ORDER-1", 100L, null)).isNotEqualTo(BASE);
    assertThat(RequestFingerprint.of("create", "ORDER-1", 100L, "")).isNotEqualTo(BASE);
  }

  @Test
  void movingTextBetweenFieldsChangesIt() {
    assertThat(RequestFingerprint.of("op", "ab", "c"))
        .isNotEqualTo(RequestFingerprint.of("op", "a", "bc"));
    assertThat(RequestFingerprint.of("op", "a;1:b"))
        .isNotEqualTo(RequestFingerprint.of("op", "a", "b"));
  }
}
