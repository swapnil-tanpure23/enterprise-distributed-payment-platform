package com.example.platform.kernel;

import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * The correlation ID of the work on this thread. It lives in the logging context, so every log line
 * carries it.
 */
public final class CorrelationId {

  public static final String HEADER = "X-Correlation-Id";

  private static final String MDC_KEY = "correlationId";
  private static final Pattern ACCEPTED = Pattern.compile("[A-Za-z0-9._-]{1,100}");

  /** Work that may throw a checked exception. */
  @FunctionalInterface
  public interface Work<E extends Exception> {
    void run() throws E;
  }

  private CorrelationId() {}

  /** The current correlation ID, or null outside a request or message. */
  public static String current() {
    return MDC.get(MDC_KEY);
  }

  /**
   * Returns the given ID when it is well formed, otherwise a new one. The strict pattern keeps text
   * from outside from forging log lines.
   */
  public static String acceptOrCreate(String supplied) {
    return supplied != null && ACCEPTED.matcher(supplied).matches()
        ? supplied
        : UUID.randomUUID().toString();
  }

  /** Runs the work under the given ID and restores the previous one afterwards. */
  public static <E extends Exception> void runWith(String id, Work<E> work) throws E {
    String previous = current();
    MDC.put(MDC_KEY, id);
    try {
      work.run();
    } finally {
      if (previous == null) {
        MDC.remove(MDC_KEY);
      } else {
        MDC.put(MDC_KEY, previous);
      }
    }
  }
}
