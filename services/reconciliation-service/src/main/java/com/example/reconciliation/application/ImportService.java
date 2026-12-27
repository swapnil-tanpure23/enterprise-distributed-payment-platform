package com.example.reconciliation.application;

import com.example.platform.kernel.UuidV7;
import com.example.reconciliation.application.Settlements.NewFile;
import com.example.reconciliation.application.Settlements.RejectedFile;
import com.example.reconciliation.domain.policy.FileRejectedException;
import com.example.reconciliation.domain.policy.SettlementReader;
import com.example.reconciliation.domain.policy.SettlementReader.Line;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Imports the provider's files. All of a file is stored and compared in one transaction, or
 * nothing. The file is moved afterwards: after a crash in between, its checksum shows that it is
 * known.
 */
@Service
public class ImportService {

  private static final Logger LOG = LoggerFactory.getLogger(ImportService.class);

  private final FileStore store;
  private final Settlements settlements;
  private final MatchingService matching;
  private final TransactionTemplate transactions;
  private final ReconciliationProperties properties;
  private final MeterRegistry meters;
  private final Clock clock;

  public ImportService(
      FileStore store,
      Settlements settlements,
      MatchingService matching,
      TransactionTemplate transactions,
      ReconciliationProperties properties,
      MeterRegistry meters,
      Clock clock) {
    this.store = store;
    this.settlements = settlements;
    this.matching = matching;
    this.transactions = transactions;
    this.properties = properties;
    this.meters = meters;
    this.clock = clock;
  }

  /** Imports every file that waits. One that fails does not hold up the others. */
  public void importWaiting() throws IOException {
    for (String name : store.incoming()) {
      try {
        importFile(name);
      } catch (IOException | RuntimeException e) { // Stays where it is and is tried again.
        LOG.warn("Cannot import a settlement file now: {}", e.toString());
      }
    }
  }

  private void importFile(String name) throws IOException {
    if (store.size(name) > properties.maxFileBytes()) {
      reject(name, null, "The file is larger than " + properties.maxFileBytes() + " bytes.");
      return;
    }
    byte[] content = store.read(name);
    String checksum = checksum(content);
    try {
      UUID id = transactions.execute(tx -> importOnce(name, checksum, content));
      store.moveToProcessed(name, id);
    } catch (FileRejectedException e) {
      reject(name, checksum, e.getMessage());
    }
  }

  private UUID importOnce(String name, String checksum, byte[] content) {
    settlements.lock();
    Optional<UUID> known = settlements.importedAs(checksum);
    if (known.isPresent()) {
      LOG.info("A settlement file has the content of {} and is not imported again", known.get());
      count("REPEATED");
      return known.get();
    }
    Instant now = now();
    var file = new SettlementReader(content, properties.provider());
    if (file.to().isAfter(now.plus(properties.clockTolerance()))) {
      throw new FileRejectedException("The period has not ended yet.");
    }
    UUID id = UuidV7.generate(now);
    settlements.insertFile(new NewFile(id, name, checksum, file.from(), file.to(), now));
    List<Line> batch = new ArrayList<>();
    for (Line line = file.next(); line != null; line = file.next()) {
      batch.add(line);
      if (batch.size() == MatchingService.BATCH) {
        settlements.insertRows(id, batch);
        batch.clear();
      }
    }
    settlements.insertRows(id, batch);
    matching.match(id);
    settlements.completeFile(id);
    LOG.info("Imported settlement file {}", id);
    count("IMPORTED");
    return id;
  }

  private void reject(String name, String checksum, String reason) throws IOException {
    UUID id = UuidV7.generate(now());
    transactions.executeWithoutResult(
        tx -> settlements.insertRejected(new RejectedFile(id, name, checksum, reason, now())));
    LOG.error("Rejected settlement file {}: {}", id, reason);
    count("REJECTED");
    store.moveToRejected(name, id);
  }

  private void count(String result) {
    meters.counter("reconciliation.files", "result", result).increment();
  }

  private static String checksum(byte[] content) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("Every JDK provides SHA-256", e);
    }
  }

  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS); // PostgreSQL's precision
  }
}
