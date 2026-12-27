package com.example.reconciliation.adapter.inbound.schedule;

import com.example.reconciliation.application.ImportService;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class ImportSchedule {

  private static final Logger LOG = LoggerFactory.getLogger(ImportSchedule.class);

  private final ImportService imports;

  ImportSchedule(ImportService imports) {
    this.imports = imports;
  }

  @Scheduled(fixedDelayString = "${app.reconciliation.poll-interval}")
  void importWaiting() {
    try {
      imports.importWaiting();
    } catch (IOException e) {
      LOG.warn("Cannot look for settlement files: {}", e.toString());
    }
  }
}
