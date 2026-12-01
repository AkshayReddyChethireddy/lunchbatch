package io.lunchbatch.order.service;

import io.lunchbatch.order.config.LunchbatchProperties;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Optional;

/**
 * Redis fast path for idempotent order placement.
 *
 * <p>A client retry with the same {@code Idempotency-Key} either gets the original order back or,
 * if the first attempt is still running, a 409 instead of a second order. The unique constraint on
 * (employee_email, idempotency_key) in Postgres remains the source of truth if Redis is flushed.
 */
@Component
public class IdempotencyGuard {

    static final String IN_FLIGHT = "IN_FLIGHT";
    private static final Duration IN_FLIGHT_TTL = Duration.ofSeconds(30);

    private final StringRedisTemplate redis;
    private final Duration completedTtl;

    public IdempotencyGuard(StringRedisTemplate redis, LunchbatchProperties props) {
        this.redis = redis;
        this.completedTtl = props.idempotencyTtl();
    }

    public sealed interface Claim permits Acquired, AlreadyCompleted {
    }

    public record Acquired() implements Claim {
    }

    public record AlreadyCompleted(long orderId) implements Claim {
    }

    public Claim claim(String employeeEmail, String idempotencyKey) {
        String key = key(employeeEmail, idempotencyKey);
        Boolean acquired = redis.opsForValue().setIfAbsent(key, IN_FLIGHT, IN_FLIGHT_TTL);
        if (Boolean.TRUE.equals(acquired)) {
            return new Acquired();
        }
        String existing = Optional.ofNullable(redis.opsForValue().get(key)).orElse(IN_FLIGHT);
        if (IN_FLIGHT.equals(existing)) {
            throw new ConflictException("REQUEST_IN_PROGRESS",
                    "A request with this Idempotency-Key is already being processed");
        }
        return new AlreadyCompleted(Long.parseLong(existing));
    }

    public void complete(String employeeEmail, String idempotencyKey, long orderId) {
        redis.opsForValue().set(key(employeeEmail, idempotencyKey), Long.toString(orderId), completedTtl);
    }

    public void release(String employeeEmail, String idempotencyKey) {
        redis.delete(key(employeeEmail, idempotencyKey));
    }

    private static String key(String employeeEmail, String idempotencyKey) {
        return "idem:order:" + employeeEmail.toLowerCase() + ":" + idempotencyKey;
    }
}
