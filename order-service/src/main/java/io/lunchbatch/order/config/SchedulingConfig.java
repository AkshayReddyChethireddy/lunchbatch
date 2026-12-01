package io.lunchbatch.order.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Background jobs (cutoff batching, outbox relay). Disabled in tests, which drive them directly. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "lunchbatch.scheduling-enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {
}
