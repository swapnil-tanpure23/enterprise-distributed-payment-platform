package com.example.merchant.application;

import com.example.merchant.domain.exception.MerchantException;
import com.example.merchant.domain.model.Merchant;
import com.example.merchant.domain.model.MerchantLimits;
import com.example.merchant.domain.model.MerchantStatus;
import com.example.merchant.domain.port.AuditLog;
import com.example.merchant.domain.port.MerchantRepository;
import com.example.platform.kernel.CurrencyCode;
import com.example.platform.kernel.UuidV7;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MerchantService {

  public record RegisterMerchant(
      String externalReference,
      String legalName,
      String displayName,
      CurrencyCode currency,
      MerchantLimits limits) {}

  private static final String TARGET = "MERCHANT";

  private final MerchantRepository merchants;
  private final AuditLog audit;
  private final Clock clock;

  public MerchantService(MerchantRepository merchants, AuditLog audit, Clock clock) {
    this.merchants = merchants;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional
  public Merchant register(RegisterMerchant command, String actor) {
    Instant now = now();
    Merchant merchant =
        new Merchant(
            UuidV7.generate(now),
            command.externalReference(),
            command.legalName(),
            command.displayName(),
            MerchantStatus.ACTIVE,
            command.currency(),
            command.limits(),
            now,
            now);
    merchants.insert(merchant);
    audit.record(
        actor,
        "MERCHANT_REGISTERED",
        TARGET,
        merchant.id(),
        Map.of("externalReference", merchant.externalReference()));
    return merchant;
  }

  @Transactional(readOnly = true)
  public Merchant get(UUID id) {
    return merchants.find(id).orElseThrow(MerchantService::notFound);
  }

  @Transactional
  public Merchant changeStatus(UUID id, MerchantStatus status, String actor) {
    Merchant before = merchants.findForUpdate(id).orElseThrow(MerchantService::notFound);
    Merchant after = before.withStatus(status, now());
    merchants.update(after);
    audit.record(
        actor,
        "MERCHANT_STATUS_CHANGED",
        TARGET,
        id,
        Map.of("from", before.status().name(), "to", status.name()));
    return after;
  }

  @Transactional
  public Merchant changeLimits(UUID id, MerchantLimits limits, String actor) {
    Merchant before = merchants.findForUpdate(id).orElseThrow(MerchantService::notFound);
    Merchant after = before.withLimits(limits, now());
    merchants.update(after);
    audit.record(
        actor,
        "MERCHANT_LIMITS_CHANGED",
        TARGET,
        id,
        Map.of("from", before.limits(), "to", limits));
    return after;
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
  }

  static MerchantException notFound() {
    return new MerchantException(
        MerchantException.Reason.MERCHANT_NOT_FOUND, "No such merchant exists.");
  }
}
