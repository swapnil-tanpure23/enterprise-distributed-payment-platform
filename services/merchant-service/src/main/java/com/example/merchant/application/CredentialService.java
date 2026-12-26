package com.example.merchant.application;

import com.example.merchant.domain.exception.MerchantException;
import com.example.merchant.domain.model.ApiCredential;
import com.example.merchant.domain.model.Merchant;
import com.example.merchant.domain.port.AuditLog;
import com.example.merchant.domain.port.CredentialRepository;
import com.example.merchant.domain.port.MerchantRepository;
import com.example.merchant.domain.port.SecretHasher;
import com.example.platform.kernel.UuidV7;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Issues, rotates, revokes and verifies merchant API keys of the form {@code prefix.secret}. */
@Service
public class CredentialService {

  /** The API key appears here once and cannot be recovered afterwards. */
  public record IssuedCredential(ApiCredential credential, String apiKey) {

    @Override
    public String toString() {
      return "IssuedCredential[" + credential.prefix() + ", apiKey=<redacted>]";
    }
  }

  private static final String TARGET = "CREDENTIAL";
  private static final SecureRandom RANDOM = new SecureRandom();

  private final CredentialRepository credentials;
  private final MerchantRepository merchants;
  private final SecretHasher hasher;
  private final AuditLog audit;
  private final Clock clock;

  public CredentialService(
      CredentialRepository credentials,
      MerchantRepository merchants,
      SecretHasher hasher,
      AuditLog audit,
      Clock clock) {
    this.credentials = credentials;
    this.merchants = merchants;
    this.hasher = hasher;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional
  public IssuedCredential issue(UUID merchantId, String actor) {
    merchants.find(merchantId).orElseThrow(MerchantService::notFound);
    IssuedCredential issued = create(merchantId, now());
    audit.record(
        actor,
        "CREDENTIAL_ISSUED",
        TARGET,
        issued.credential().id(),
        Map.of("prefix", issued.credential().prefix()));
    return issued;
  }

  @Transactional
  public IssuedCredential rotate(
      UUID merchantId, UUID credentialId, Duration gracePeriod, String actor) {
    Instant now = now();
    ApiCredential old = locked(merchantId, credentialId);
    credentials.update(old.supersede(now, gracePeriod));
    IssuedCredential replacement = create(merchantId, now);
    audit.record(
        actor,
        "CREDENTIAL_ROTATED",
        TARGET,
        credentialId,
        Map.of(
            "replacementId",
            replacement.credential().id().toString(),
            "gracePeriodSeconds",
            gracePeriod.toSeconds()));
    return replacement;
  }

  @Transactional
  public void revoke(UUID merchantId, UUID credentialId, String actor) {
    credentials.update(locked(merchantId, credentialId).revoke(now()));
    audit.record(actor, "CREDENTIAL_REVOKED", TARGET, credentialId, Map.of());
  }

  @Transactional(readOnly = true)
  public List<ApiCredential> list(UUID merchantId) {
    merchants.find(merchantId).orElseThrow(MerchantService::notFound);
    return credentials.findByMerchant(merchantId);
  }

  /**
   * Returns the merchant that owns the key, or empty when it is unknown, expired or revoked.
   *
   * <p>Not transactional, so the deliberately slow hash comparison does not hold a connection. An
   * unknown prefix returns early: prefixes are not secret, and hashing for every guess would hand
   * attackers a cheap way to burn CPU.
   */
  public Optional<Merchant> verify(String apiKey) {
    int separator = apiKey.indexOf('.');
    if (separator < 0) {
      return Optional.empty();
    }
    String secret = apiKey.substring(separator + 1);
    return credentials
        .findByPrefix(apiKey.substring(0, separator))
        .filter(c -> c.isUsableAt(clock.instant()))
        .filter(c -> hasher.matches(secret, c.secretHash()))
        .flatMap(c -> merchants.find(c.merchantId()));
  }

  private ApiCredential locked(UUID merchantId, UUID credentialId) {
    return credentials
        .findForUpdate(merchantId, credentialId)
        .orElseThrow(
            () ->
                new MerchantException(
                    MerchantException.Reason.CREDENTIAL_NOT_FOUND, "No such credential exists."));
  }

  private IssuedCredential create(UUID merchantId, Instant now) {
    String prefix = "ppk_" + HexFormat.of().formatHex(randomBytes(6));
    String secret = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes(32));
    ApiCredential credential =
        ApiCredential.issue(UuidV7.generate(now), merchantId, prefix, hasher.hash(secret), now);
    credentials.insert(credential);
    return new IssuedCredential(credential, prefix + "." + secret);
  }

  private static byte[] randomBytes(int length) {
    byte[] bytes = new byte[length];
    RANDOM.nextBytes(bytes);
    return bytes;
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }
}
