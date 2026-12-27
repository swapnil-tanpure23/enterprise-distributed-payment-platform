package com.example.reconciliation.adapter.inbound.rest;

import com.example.platform.kernel.PublicId;
import com.example.reconciliation.application.ExceptionQueue;
import com.example.reconciliation.application.ExceptionQueue.Count;
import com.example.reconciliation.application.ExceptionQueue.Entry;
import com.example.reconciliation.application.ExceptionQueue.File;
import com.example.reconciliation.application.ExceptionQueue.Filter;
import com.example.reconciliation.application.ExceptionQueue.Report;
import com.example.reconciliation.application.ExceptionQueue.Row;
import com.example.reconciliation.application.ExceptionQueue.Status;
import com.example.reconciliation.application.ExceptionService;
import com.example.reconciliation.application.MatchingService;
import com.example.reconciliation.domain.exception.ReconciliationException;
import com.example.reconciliation.domain.exception.ReconciliationException.Reason;
import com.example.reconciliation.domain.model.MatchStatus;
import com.example.reconciliation.domain.model.Operation;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/reconciliation")
class ReconciliationController {

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record FileResponse(
      UUID fileId,
      String name,
      String status,
      String rejection,
      Instant periodFrom,
      Instant periodTo,
      int rowCount,
      Instant receivedAt) {

    static FileResponse from(File f) {
      return new FileResponse(
          f.id(), f.name(), f.status(), f.rejection(), f.from(), f.to(), f.rows(), f.receivedAt());
    }
  }

  record FilesResponse(List<FileResponse> items) {}

  record TotalResponse(String currency, long captured, long refunded, long net) {}

  record ReportResponse(FileResponse file, Map<String, Long> rows, List<TotalResponse> totals) {

    static ReportResponse from(Report r) {
      return new ReportResponse(
          FileResponse.from(r.file()),
          counts(r.rows()),
          r.totals().stream()
              .map(
                  t ->
                      new TotalResponse(
                          t.currency(),
                          t.capturedMinor(),
                          t.refundedMinor(),
                          t.capturedMinor() - t.refundedMinor()))
              .toList());
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record SummaryResponse(
      Map<String, Long> operations, Map<String, Long> openExceptions, Instant oldestAwaitingFile) {}

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record OursResponse(
      UUID operationId,
      Operation.Type type,
      Operation.Outcome outcome,
      String paymentId,
      String refundId,
      String providerReference,
      long amount,
      String currency,
      Instant requestedAt,
      Instant completedAt) {

    static OursResponse from(Operation o) {
      boolean refund = o.type() == Operation.Type.REFUND;
      return new OursResponse(
          o.id(),
          o.type(),
          o.outcome(),
          PublicId.PAYMENT.encode(o.paymentId()),
          refund ? PublicId.REFUND.encode(o.id()) : null,
          o.providerReference(),
          o.amountMinor(),
          o.currency(),
          o.requestedAt(),
          o.completedAt());
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record ProvidersResponse(
      UUID fileId,
      int line,
      String rowReference,
      String providerReference,
      String operationReference,
      String status,
      Long amount,
      String currency,
      Instant occurredAt) {

    static ProvidersResponse from(Row r) {
      return new ProvidersResponse(
          r.fileId(),
          r.line(),
          r.rowReference(),
          r.providerReference(),
          r.ourReference(),
          r.status(),
          r.amountMinor(),
          r.currency(),
          r.occurredAt());
    }
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  record ExceptionResponse(
      long exceptionId,
      MatchStatus category,
      String reason,
      Status status,
      String possibleAction,
      OursResponse ours,
      ProvidersResponse providers,
      Instant openedAt,
      Instant closedAt,
      String decidedBy,
      String note) {

    static ExceptionResponse from(Entry e) {
      String action = e.resolvable() ? "RESOLVE" : "CLOSE";
      return new ExceptionResponse(
          e.id(),
          e.category(),
          e.reason(),
          e.status(),
          e.status() == Status.CLOSED ? null : action,
          e.operation() == null ? null : OursResponse.from(e.operation()),
          e.row() == null ? null : ProvidersResponse.from(e.row()),
          e.openedAt(),
          e.closedAt(),
          e.decidedBy(),
          e.note());
    }
  }

  record ExceptionsResponse(List<ExceptionResponse> items) {}

  record DecisionRequest(@NotBlank @Size(max = 500) String note) {}

  private final ExceptionQueue queue;
  private final ExceptionService exceptions;
  private final MatchingService matching;

  ReconciliationController(
      ExceptionQueue queue, ExceptionService exceptions, MatchingService matching) {
    this.queue = queue;
    this.exceptions = exceptions;
    this.matching = matching;
  }

  @GetMapping("/summary")
  SummaryResponse summary() {
    var s = queue.summary();
    return new SummaryResponse(
        counts(s.operations()), counts(s.openExceptions()), s.oldestAwaitingFile());
  }

  @GetMapping("/files")
  FilesResponse files(
      @RequestParam(required = false) UUID before,
      @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
    return new FilesResponse(queue.files(before, limit).stream().map(FileResponse::from).toList());
  }

  @GetMapping("/files/{fileId}")
  ReportResponse report(@PathVariable UUID fileId) {
    return queue
        .report(fileId)
        .map(ReportResponse::from)
        .orElseThrow(
            () -> new ReconciliationException(Reason.FILE_NOT_FOUND, "No such file exists."));
  }

  @PostMapping("/files/{fileId}/reprocess")
  ReportResponse reprocess(@PathVariable UUID fileId) {
    matching.reprocess(fileId);
    return report(fileId);
  }

  @GetMapping("/exceptions")
  ExceptionsResponse list(
      @RequestParam(required = false) Status status,
      @RequestParam(required = false) MatchStatus category,
      @RequestParam(required = false) Long after,
      @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
    return new ExceptionsResponse(
        queue.list(new Filter(status, category, after), limit).stream()
            .map(ExceptionResponse::from)
            .toList());
  }

  @GetMapping("/exceptions/{exceptionId}")
  ExceptionResponse get(@PathVariable long exceptionId) {
    return ExceptionResponse.from(exceptions.find(exceptionId));
  }

  @PostMapping("/exceptions/{exceptionId}/resolve")
  @ResponseStatus(HttpStatus.ACCEPTED)
  ExceptionResponse resolve(
      @PathVariable long exceptionId,
      @Valid @RequestBody DecisionRequest request,
      Principal analyst) {
    return ExceptionResponse.from(
        exceptions.resolve(exceptionId, analyst.getName(), request.note()));
  }

  @PostMapping("/exceptions/{exceptionId}/close")
  ExceptionResponse close(
      @PathVariable long exceptionId,
      @Valid @RequestBody DecisionRequest request,
      Principal analyst) {
    return ExceptionResponse.from(exceptions.close(exceptionId, analyst.getName(), request.note()));
  }

  private static Map<String, Long> counts(List<Count> counts) {
    Map<String, Long> map = new LinkedHashMap<>();
    counts.forEach(c -> map.put(c.name(), c.count()));
    return map;
  }
}
