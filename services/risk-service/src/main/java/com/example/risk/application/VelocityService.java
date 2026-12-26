package com.example.risk.application;

import com.example.platform.messaging.Inbox;
import com.example.risk.domain.model.AcceptedPayment;
import com.example.risk.domain.port.VelocityBuckets;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class VelocityService {

  private static final String CONSUMER = "velocity";

  private final Inbox inbox;
  private final VelocityBuckets buckets;

  public VelocityService(Inbox inbox, VelocityBuckets buckets) {
    this.inbox = inbox;
    this.buckets = buckets;
  }

  /**
   * Counts a payment once per event. Returns false for a repeat. The inbox entry and the count
   * commit together, so a crash leaves both or neither.
   */
  @Transactional
  public boolean count(UUID eventId, AcceptedPayment payment) {
    if (!inbox.markProcessed(CONSUMER, eventId)) {
      return false;
    }
    buckets.add(payment);
    return true;
  }
}
