package com.example.risk.application;

import com.example.risk.domain.exception.RiskException;
import com.example.risk.domain.exception.RiskException.Reason;
import com.example.risk.domain.model.Decision;
import com.example.risk.domain.model.RiskLevel;
import com.example.risk.domain.port.Decisions;
import com.example.risk.domain.port.Decisions.Decided;
import com.example.risk.domain.port.Decisions.Review;
import com.example.risk.domain.port.MerchantLevels;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What risk analysts do. */
@Service
public class ReviewService {

  private final Decisions decisions;
  private final MerchantLevels levels;
  private final RiskEvents events;
  private final Clock clock;

  public ReviewService(Decisions decisions, MerchantLevels levels, RiskEvents events, Clock clock) {
    this.decisions = decisions;
    this.levels = levels;
    this.events = events;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public List<Decided> awaitingReview(int limit) {
    return decisions.awaitingReview(limit);
  }

  /** Settles a payment held for review. Repeating the same decision returns the first one. */
  @Transactional
  public Review decide(UUID paymentId, boolean approve, String note, String analyst) {
    decisions
        .findForUpdate(paymentId)
        .filter(d -> d.assessment().decision() == Decision.REVIEW)
        .orElseThrow(
            () ->
                new RiskException(
                    Reason.REVIEW_NOT_FOUND, "No payment with this ID was held for review."));
    Decision decision = approve ? Decision.APPROVE : Decision.DECLINE;
    var earlier = decisions.findReview(paymentId);
    if (earlier.isPresent()) {
      if (earlier.get().decision() != decision) {
        throw new RiskException(
            Reason.REVIEW_ALREADY_DECIDED,
            "This payment was already reviewed: " + earlier.get().decision() + ".");
      }
      return earlier.get();
    }
    var review =
        new Review(decision, note, analyst, clock.instant().truncatedTo(ChronoUnit.MICROS));
    decisions.insertReview(paymentId, review);
    events.reviewed(paymentId, decision, null);
    return review;
  }

  @Transactional
  public void setMerchantLevel(UUID merchantId, RiskLevel level, String note, String analyst) {
    levels.set(merchantId, level, note, analyst, clock.instant());
  }
}
