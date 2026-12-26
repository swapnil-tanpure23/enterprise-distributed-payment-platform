package com.example.merchant.domain.port;

public interface SecretHasher {

  String hash(String secret);

  boolean matches(String secret, String hash);
}
