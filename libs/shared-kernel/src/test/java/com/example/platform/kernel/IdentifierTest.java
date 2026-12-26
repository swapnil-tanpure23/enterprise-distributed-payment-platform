package com.example.platform.kernel;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class IdentifierTest {

  @Test
  void uuidV7CarriesVersionVariantAndTimestamp() {
    Instant now = Instant.parse("2026-12-24T12:00:00.123Z");

    UUID id = UuidV7.generate(now);

    assertThat(id.version()).isEqualTo(7);
    assertThat(id.variant()).isEqualTo(2);
    assertThat(id.getMostSignificantBits() >>> 16).isEqualTo(now.toEpochMilli());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "00000000-0000-0000-0000-000000000000",
        "ffffffff-ffff-ffff-ffff-ffffffffffff",
        "7fffffff-ffff-ffff-8000-000000000001",
        "f91a8e00-7d16-4c93-a4f4-13ec5d13a202"
      })
  void publicIdRoundTrips(String uuid) {
    UUID id = UUID.fromString(uuid);

    assertThat(PublicId.PAYMENT.decode(PublicId.PAYMENT.encode(id))).contains(id);
  }

  @Test
  void publicIdOfOneTypeIsNotAcceptedAsAnother() {
    String merchantId = PublicId.MERCHANT.encode(UuidV7.generate(Instant.now()));

    assertThat(PublicId.PAYMENT.decode(merchantId)).isEmpty();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(
      strings = {
        "",
        "pay_",
        "pay_123",
        "pay_ZZZZZZZZZZZZZZZZZZZZZZZZZZ", // more than 128 bits
        "pay_0000000000000000000000000U", // U is not in the alphabet
        "pay_0000000000000000000000000a", // lower case is not canonical
        "f91a8e00-7d16-4c93-a4f4-13ec5d13a202"
      })
  void malformedPublicIdIsRejected(String text) {
    assertThat(PublicId.PAYMENT.decode(text)).isEmpty();
  }
}
