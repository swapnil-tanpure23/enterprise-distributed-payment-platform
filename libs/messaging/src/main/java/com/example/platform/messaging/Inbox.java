package com.example.platform.messaging;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Remembers processed events, so that a repeated delivery has no further effect. */
public class Inbox {

  private final JdbcClient jdbc;

  public Inbox(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Returns true the first time a consumer sees an event. Must run in the transaction that applies
   * the event's effect, so that both commit or neither does.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean markProcessed(String consumer, UUID eventId) {
    return jdbc.sql(
                """
                INSERT INTO inbox_processed_events (consumer_name, event_id)
                VALUES (:consumer, :eventId)
                ON CONFLICT (consumer_name, event_id) DO NOTHING
                """)
            .param("consumer", consumer)
            .param("eventId", eventId)
            .update()
        == 1;
  }
}
