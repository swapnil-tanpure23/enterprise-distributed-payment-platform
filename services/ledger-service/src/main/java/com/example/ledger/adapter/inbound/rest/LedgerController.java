package com.example.ledger.adapter.inbound.rest;

import com.example.ledger.application.LedgerQueryService;
import com.example.ledger.application.LedgerQueryService.AccountBalance;
import com.example.ledger.application.PostingService;
import com.example.ledger.application.PostingService.Entry;
import com.example.ledger.application.PostingService.Side;
import com.example.ledger.domain.model.AccountType;
import com.example.ledger.domain.model.Journal;
import com.example.ledger.domain.model.JournalLine;
import com.example.ledger.domain.port.Balances;
import com.example.platform.kernel.CurrencyCode;
import com.example.platform.kernel.PublicId;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ledger")
class LedgerController {

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record AccountResponse(
      String code,
      String name,
      AccountType type,
      String merchantId,
      CurrencyCode currency,
      long balance) {

    static AccountResponse from(AccountBalance b) {
      var a = b.account();
      return new AccountResponse(
          a.code(),
          a.name(),
          a.type(),
          a.merchantId() == null ? null : PublicId.MERCHANT.encode(a.merchantId()),
          a.currency(),
          b.balanceMinor());
    }
  }

  record AccountsResponse(List<AccountResponse> items) {}

  record LineResponse(String account, CurrencyCode currency, long debit, long credit) {

    static LineResponse from(JournalLine l) {
      return new LineResponse(l.accountCode(), l.currency(), l.debitMinor(), l.creditMinor());
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record JournalResponse(
      UUID journalId,
      UUID operationId,
      Journal.Type type,
      String paymentId,
      String description,
      List<LineResponse> lines,
      String postedBy,
      Instant postedAt) {

    static JournalResponse from(Journal j) {
      return new JournalResponse(
          j.id(),
          j.operationId(),
          j.type(),
          j.paymentId() == null ? null : PublicId.PAYMENT.encode(j.paymentId()),
          j.description(),
          j.lines().stream().map(LineResponse::from).toList(),
          j.postedBy(),
          j.postedAt());
    }
  }

  record JournalsResponse(List<JournalResponse> items) {}

  record EntryRequest(
      @NotBlank @Size(max = 80) String account, @NotNull Side side, @Min(1) long amount) {}

  record AdjustmentRequest(
      String paymentId,
      @NotBlank @Size(max = 240) String description,
      @NotNull @Size(min = 2, max = 50) List<@NotNull @Valid EntryRequest> entries) {}

  record CheckResponse(boolean passed, long unbalancedJournals, long wrongBalances) {

    static CheckResponse from(Balances.Check c) {
      return new CheckResponse(c.passed(), c.unbalancedJournals(), c.wrongBalances());
    }
  }

  private final LedgerQueryService ledger;
  private final PostingService postings;

  LedgerController(LedgerQueryService ledger, PostingService postings) {
    this.ledger = ledger;
    this.postings = postings;
  }

  @GetMapping("/accounts")
  AccountsResponse accounts(
      @RequestParam(required = false) String merchantId,
      @RequestParam(required = false) String after,
      @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
    UUID merchant = merchantId == null ? null : decode(PublicId.MERCHANT, merchantId);
    return new AccountsResponse(
        ledger.balances(merchant, after, limit).stream().map(AccountResponse::from).toList());
  }

  @GetMapping("/journals")
  JournalsResponse journals(@RequestParam String paymentId) {
    return new JournalsResponse(
        ledger.journalsOf(decode(PublicId.PAYMENT, paymentId)).stream()
            .map(JournalResponse::from)
            .toList());
  }

  @PutMapping("/adjustments/{operationId}")
  JournalResponse adjust(
      @PathVariable UUID operationId,
      @Valid @RequestBody AdjustmentRequest request,
      Principal analyst) {
    UUID payment =
        request.paymentId() == null ? null : decode(PublicId.PAYMENT, request.paymentId());
    var entries =
        request.entries().stream().map(e -> new Entry(e.account(), e.side(), e.amount())).toList();
    return JournalResponse.from(
        postings.postAdjustment(
            operationId, payment, request.description(), entries, analyst.getName()));
  }

  @GetMapping("/check")
  CheckResponse check() {
    return CheckResponse.from(ledger.check());
  }

  /** Answers with what was wrong before. */
  @PostMapping("/balances/rebuild")
  CheckResponse rebuild(Principal analyst) {
    return CheckResponse.from(ledger.rebuildBalances(analyst.getName()));
  }

  private static UUID decode(PublicId kind, String id) {
    return kind.decode(id).orElseThrow(InvalidIdException::new);
  }

  static class InvalidIdException extends RuntimeException {}
}
