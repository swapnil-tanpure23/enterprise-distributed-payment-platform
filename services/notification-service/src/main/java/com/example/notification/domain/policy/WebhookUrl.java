package com.example.notification.domain.policy;

import com.example.notification.domain.exception.NotificationException;
import com.example.notification.domain.exception.NotificationException.Reason;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.regex.Pattern;

/**
 * The form a webhook URL must have. Which address its host leads to is checked at every connection,
 * because that can change at any time.
 */
public final class WebhookUrl {

  public static final int MAX_LENGTH = 2_000;

  /** Has a dot and a last label that starts with a letter, so it is no IP address in disguise. */
  private static final Pattern PUBLIC_NAME =
      Pattern.compile(
          "([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]([a-z0-9-]{0,61}[a-z0-9])",
          Pattern.CASE_INSENSITIVE);

  private WebhookUrl() {}

  /** Returns the parsed URL or fails with URL_NOT_ALLOWED. */
  public static URI check(String url, boolean allowInsecure) {
    URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException e) {
      throw refused("It is not a valid URL.");
    }
    if (url.length() > MAX_LENGTH || uri.getHost() == null) {
      throw refused("It is not a complete URL or too long.");
    }
    if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
      throw refused("It must not contain credentials or a fragment.");
    }
    boolean http = "http".equalsIgnoreCase(uri.getScheme());
    boolean https = "https".equalsIgnoreCase(uri.getScheme());
    if (allowInsecure && (http || https)) {
      return uri;
    }
    if (!https || uri.getPort() != -1 && uri.getPort() != 443) {
      throw refused("It must use https on port 443.");
    }
    if (!PUBLIC_NAME.matcher(uri.getHost()).matches()) {
      throw refused("Its host must be a public domain name.");
    }
    return uri;
  }

  private static NotificationException refused(String why) {
    return new NotificationException(Reason.URL_NOT_ALLOWED, "This URL cannot be used. " + why);
  }
}
