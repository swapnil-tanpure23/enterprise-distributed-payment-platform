package com.example.platform.kernel;

import java.math.BigInteger;
import java.util.Optional;
import java.util.UUID;

/**
 * External form of an internal UUID, such as {@code pay_01JG...}: a type prefix plus the 128 bits
 * in Crockford base32. The prefix stops one kind of identifier being accepted as another.
 */
public enum PublicId {
  PAYMENT("pay_"),
  MERCHANT("mer_"),
  CREDENTIAL("crd_"),
  REFUND("ref_"),
  EVENT("evt_"),
  WEBHOOK_ENDPOINT("whe_"),
  WEBHOOK_DELIVERY("whd_");

  private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
  private static final int ENCODED_LENGTH = 26;

  private final String prefix;

  PublicId(String prefix) {
    this.prefix = prefix;
  }

  public String encode(UUID id) {
    BigInteger value =
        unsigned(id.getMostSignificantBits())
            .shiftLeft(64)
            .or(unsigned(id.getLeastSignificantBits()));
    char[] out = new char[ENCODED_LENGTH];
    for (int i = ENCODED_LENGTH - 1; i >= 0; i--) {
      out[i] = ALPHABET.charAt(value.intValue() & 31);
      value = value.shiftRight(5);
    }
    return prefix + new String(out);
  }

  /** Returns empty for anything that is not exactly what {@link #encode} would have produced. */
  public Optional<UUID> decode(String text) {
    if (text == null
        || !text.startsWith(prefix)
        || text.length() != prefix.length() + ENCODED_LENGTH) {
      return Optional.empty();
    }
    BigInteger value = BigInteger.ZERO;
    for (int i = prefix.length(); i < text.length(); i++) {
      int digit = ALPHABET.indexOf(text.charAt(i));
      if (digit < 0) {
        return Optional.empty();
      }
      value = value.shiftLeft(5).or(BigInteger.valueOf(digit));
    }
    if (value.bitLength() > 128) {
      return Optional.empty();
    }
    return Optional.of(new UUID(value.shiftRight(64).longValue(), value.longValue()));
  }

  private static BigInteger unsigned(long bits) {
    return new BigInteger(Long.toUnsignedString(bits));
  }
}
