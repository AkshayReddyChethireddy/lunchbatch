package io.lunchbatch.order.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "lunchbatch")
public record LunchbatchProperties(
        String eventsStream,
        Duration idempotencyTtl,
        long cutoffScanIntervalMs,
        long outboxRelayIntervalMs,
        int outboxBatchSize) {
}
