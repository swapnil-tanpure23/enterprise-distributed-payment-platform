package com.example.processor.domain.port;

import com.example.processor.domain.model.Charge;

/**
 * An external payment provider, in our terms. Implementations translate every technical failure
 * into one of these results and throw nothing.
 */
public interface PaymentProvider {

  sealed interface Result {}

  /** The provider executed the charge and gave its verdict. */
  record Executed(boolean captured, String reference, String code) implements Result {}

  /** The charge certainly did not happen. */
  record NotExecuted(String code) implements Result {}

  /** The charge may or may not have happened. */
  record Ambiguous(String reason) implements Result {}

  /** The provider does not know the charge. A request still on its way may yet change that. */
  record NotFound() implements Result {}

  String name();

  /** Never returns {@link NotFound}. */
  Result submit(Charge charge);

  /** Returns {@link Executed}, {@link NotFound}, or {@link Ambiguous} when it cannot tell. */
  Result lookUp(Charge charge);
}
