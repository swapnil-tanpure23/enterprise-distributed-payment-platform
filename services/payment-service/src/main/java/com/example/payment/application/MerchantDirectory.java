package com.example.payment.application;

import java.util.Optional;

public interface MerchantDirectory {

  /** The merchant's identity cannot be established, so the request must be refused. */
  class UnavailableException extends RuntimeException {
    public UnavailableException(String message, Throwable cause) {
      super(message, cause);
    }
  }

  /** Returns empty for an invalid key and throws {@link UnavailableException} when unsure. */
  Optional<MerchantProfile> authenticate(String apiKey);
}
