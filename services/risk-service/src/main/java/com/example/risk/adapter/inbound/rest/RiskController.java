package com.example.risk.adapter.inbound.rest;

import com.example.platform.kernel.PublicId;
import com.example.risk.application.ReviewService;
import com.example.risk.domain.exception.RiskException;
import com.example.risk.domain.model.Decision;
import com.example.risk.domain.model.RiskLevel;
import com.example.risk.domain.port.Decisions.Decided;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/risk")
class RiskController {

  enum ReviewDecision {
    APPROVE,
    DECLINE
  }

  record ReviewRequest(@NotNull ReviewDecision decision, @NotBlank @Size(max = 500) String note) {}

  record ReviewResponse(
      String paymentId, Decision decision, String reviewedBy, Instant reviewedAt) {}

  record LevelRequest(@NotNull RiskLevel level, @NotBlank @Size(max = 500) String note) {}

  record HeldPayment(
      String paymentId,
      String merchantId,
      long amount,
      String currency,
      List<String> reasonCodes,
      String ruleSetVersion,
      Instant requestedAt,
      Instant heldAt) {

    static HeldPayment from(Decided d) {
      var p = d.payment();
      return new HeldPayment(
          PublicId.PAYMENT.encode(p.paymentId()),
          PublicId.MERCHANT.encode(p.merchantId()),
          p.amountMinor(),
          p.currency(),
          d.assessment().reasonCodes(),
          d.assessment().ruleSetVersion(),
          p.requestedAt(),
          d.decidedAt());
    }
  }

  record HeldPayments(List<HeldPayment> items) {}

  private final ReviewService reviews;

  RiskController(ReviewService reviews) {
    this.reviews = reviews;
  }

  @GetMapping("/reviews")
  HeldPayments awaitingReview(@RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
    return new HeldPayments(reviews.awaitingReview(limit).stream().map(HeldPayment::from).toList());
  }

  @PutMapping("/reviews/{paymentId}")
  ReviewResponse decide(
      @PathVariable String paymentId,
      @Valid @RequestBody ReviewRequest request,
      Principal analyst) {
    var id =
        PublicId.PAYMENT
            .decode(paymentId)
            .orElseThrow(
                () ->
                    new RiskException(
                        RiskException.Reason.REVIEW_NOT_FOUND,
                        "No payment with this ID was held for review."));
    var review =
        reviews.decide(
            id, request.decision() == ReviewDecision.APPROVE, request.note(), analyst.getName());
    return new ReviewResponse(
        paymentId, review.decision(), review.reviewedBy(), review.reviewedAt());
  }

  /** Merchants belong to Merchant Service, so an unknown one is accepted here. */
  @PutMapping("/merchants/{merchantId}/level")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void setLevel(
      @PathVariable String merchantId,
      @Valid @RequestBody LevelRequest request,
      Principal analyst) {
    var id =
        PublicId.MERCHANT
            .decode(merchantId)
            .orElseThrow(
                () ->
                    new RiskException(
                        RiskException.Reason.MERCHANT_NOT_FOUND, "This is not a merchant ID."));
    reviews.setMerchantLevel(id, request.level(), request.note(), analyst.getName());
  }
}
