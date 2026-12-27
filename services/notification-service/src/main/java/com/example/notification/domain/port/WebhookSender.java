package com.example.notification.domain.port;

import java.net.URI;
import java.util.Map;

/** Sends one request to a merchant's server. Reports every failure as a result. */
public interface WebhookSender {

  /**
   * @param httpStatus null if there was no answer
   * @param errorCode null after a 2xx answer
   * @param body the beginning of a 2xx answer, if it was asked for
   */
  record Result(Integer httpStatus, String errorCode, String body) {

    public boolean accepted() {
      return errorCode == null;
    }
  }

  Result send(URI url, Map<String, String> headers, String body, boolean readAnswer);
}
