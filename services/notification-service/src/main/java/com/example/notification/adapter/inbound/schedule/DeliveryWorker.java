package com.example.notification.adapter.inbound.schedule;

import com.example.notification.application.DeliveryService;
import com.example.notification.application.WebhookProperties;
import com.example.notification.domain.port.Deliveries.Claimed;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Sends due webhooks, a bounded number at a time. */
@Component
class DeliveryWorker implements DisposableBean {

  private static final Logger LOG = LoggerFactory.getLogger(DeliveryWorker.class);

  private final DeliveryService deliveries;
  private final Semaphore free;
  private final AtomicInteger requests = new AtomicInteger();
  private volatile boolean stopping;
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

  DeliveryWorker(DeliveryService deliveries, WebhookProperties properties) {
    this.deliveries = deliveries;
    this.free = new Semaphore(properties.concurrency());
  }

  /** Finds deliveries that have become due. */
  @Scheduled(fixedDelayString = "${app.webhooks.poll-interval}")
  void poll() {
    // One at a time, because simultaneous claims could exceed the limit per endpoint. Whoever is
    // claiming looks once more for all who asked meanwhile.
    if (requests.getAndIncrement() > 0) {
      return;
    }
    int seen = 1;
    do {
      claim();
      seen = requests.addAndGet(-seen);
    } while (seen > 0);
  }

  private void claim() {
    int slots = free.drainPermits();
    int used = 0;
    try {
      if (slots > 0 && !stopping) {
        for (Claimed claim : deliveries.claim(slots)) {
          threads.execute(() -> work(claim));
          used++;
        }
      }
    } catch (RuntimeException | Error e) { // Thrown further, it would end all deliveries for good.
      LOG.warn("Cannot look for due webhooks: {}", e.toString());
    } finally {
      free.release(slots - used);
    }
  }

  private void work(Claimed claim) {
    try {
      deliveries.attempt(claim);
    } catch (RuntimeException e) { // The lease runs out and the delivery is picked up again.
      LOG.error("Delivery {} was interrupted", claim.id(), e);
    } finally {
      free.release();
      poll(); // The same endpoint may have more waiting.
    }
  }

  /** Lets requests in progress finish. Any that do not are repeated after the restart. */
  @Override
  public void destroy() throws InterruptedException {
    stopping = true;
    threads.shutdown();
    if (!threads.awaitTermination(12, TimeUnit.SECONDS)) {
      LOG.warn("Stopping with webhooks still in progress");
    }
  }
}
