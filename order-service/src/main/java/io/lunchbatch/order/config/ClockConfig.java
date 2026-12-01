package io.lunchbatch.order.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class ClockConfig {
    /** Injected everywhere "now" matters so cutoff logic is testable. */
    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
