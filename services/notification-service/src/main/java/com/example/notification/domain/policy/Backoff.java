package com.example.notification.domain.policy;

import java.time.Duration;

/** Waits longer after every failure, up to a maximum. */
public record Backoff(Duration initial, Duration max) {

  /**
   * @param attempt the attempt that just failed, counted from 1
   * @param random from 0 to 1; spreads retries out so that they do not come in waves
   */
  public Duration after(int attempt, double random) {
    long doubled = initial.toMillis() << Math.min(attempt - 1, 20);
    long ceiling = Math.min(max.toMillis(), doubled);
    return Duration.ofMillis(Math.round(ceiling * (0.5 + random / 2)));
  }
}
