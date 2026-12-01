package io.lunchbatch.order.service;

import io.lunchbatch.order.domain.LunchDropRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;

/** Periodically batches every drop whose ordering cutoff has passed. Safe to run on every replica. */
@Component
public class CutoffScheduler {

    private static final Logger log = LoggerFactory.getLogger(CutoffScheduler.class);
    private static final int SCAN_LIMIT = 100;

    private final LunchDropRepository drops;
    private final BatchService batchService;
    private final Clock clock;

    public CutoffScheduler(LunchDropRepository drops, BatchService batchService, Clock clock) {
        this.drops = drops;
        this.batchService = batchService;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${lunchbatch.cutoff-scan-interval-ms}")
    public void run() {
        try {
            batchDueDrops();
        } catch (Exception e) {
            log.warn("cutoff scan failed, will retry: {}", e.getMessage());
        }
    }

    public int batchDueDrops() {
        int batched = 0;
        for (Long dropId : drops.findDueForBatching(Instant.now(clock), SCAN_LIMIT)) {
            if (batchService.closeDrop(dropId).isPresent()) {
                batched++;
            }
        }
        return batched;
    }
}
