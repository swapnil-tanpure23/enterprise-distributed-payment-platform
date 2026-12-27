package com.example.processor.adapter.inbound.schedule;

import com.example.processor.application.OperationProperties;
import com.example.processor.application.OperationService;
import com.example.processor.application.OperationStore.Claimed;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Works on due operations, a bounded number at a time. */
@Component
class OperationWorker implements DisposableBean {

  private static final Logger LOG = LoggerFactory.getLogger(OperationWorker.class);

  private final OperationService operations;
  private final Semaphore free;
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

  OperationWorker(OperationService operations, OperationProperties properties) {
    this.operations = operations;
    this.free = new Semaphore(properties.concurrency());
  }

  @Scheduled(fixedDelayString = "${app.operations.poll-interval}")
  void poll() {
    int slots = free.drainPermits();
    int used = 0;
    try {
      if (slots > 0) {
        for (Claimed claim : operations.claim(slots)) {
          threads.execute(() -> work(claim));
          used++;
        }
      }
    } catch (RuntimeException e) {
      LOG.warn("Cannot look for provider operations: {}", e.toString());
    } finally {
      free.release(slots - used);
    }
  }

  private void work(Claimed claim) {
    try {
      operations.execute(claim);
    } catch (RuntimeException e) { // The lease runs out and the operation is picked up again.
      LOG.error("Operation {} was interrupted", claim.operation().operationId(), e);
    } finally {
      free.release();
    }
  }

  /** Lets calls in progress finish. Any that do not are resolved after the restart. */
  @Override
  public void destroy() throws InterruptedException {
    threads.shutdown();
    if (!threads.awaitTermination(10, TimeUnit.SECONDS)) {
      LOG.warn("Stopping with provider operations still in progress");
    }
  }
}
