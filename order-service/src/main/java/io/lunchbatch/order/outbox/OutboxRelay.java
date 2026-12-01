package io.lunchbatch.order.outbox;

import io.lunchbatch.order.config.LunchbatchProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Publishes committed outbox rows to a Redis Stream.
 *
 * <p>Rows are claimed with {@code FOR UPDATE SKIP LOCKED}, so any number of replicas can run the
 * relay concurrently without publishing the same row twice in the normal case. If Redis accepts an
 * event but the DB commit then fails, the event is re-published on the next run, so delivery is
 * at-least-once and consumers de-duplicate on {@code eventId}.
 */
@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcClient jdbc;
    private final StringRedisTemplate redis;
    private final LunchbatchProperties props;

    public OutboxRelay(JdbcClient jdbc, StringRedisTemplate redis, LunchbatchProperties props) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.props = props;
    }

    record PendingEvent(long id, String eventId, String aggregateType, String aggregateId,
                        String eventType, String payload) {
    }

    @Scheduled(fixedDelayString = "${lunchbatch.outbox-relay-interval-ms}")
    public void scheduledRelay() {
        try {
            relayOnce();
        } catch (Exception e) {
            log.warn("outbox relay run failed, will retry: {}", e.getMessage());
        }
    }

    /** @return number of events published in this run */
    @Transactional
    public int relayOnce() {
        List<PendingEvent> pending = jdbc.sql("""
                        select id, event_id::text as event_id, aggregate_type, aggregate_id, event_type, payload::text as payload
                        from outbox_event
                        where published_at is null
                        order by id
                        limit :limit
                        for update skip locked
                        """)
                .param("limit", props.outboxBatchSize())
                .query((rs, n) -> new PendingEvent(
                        rs.getLong("id"), rs.getString("event_id"), rs.getString("aggregate_type"),
                        rs.getString("aggregate_id"), rs.getString("event_type"), rs.getString("payload")))
                .list();

        for (PendingEvent e : pending) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("eventId", e.eventId());
            fields.put("eventType", e.eventType());
            fields.put("aggregateType", e.aggregateType());
            fields.put("aggregateId", e.aggregateId());
            fields.put("payload", e.payload());
            MapRecord<String, String, String> record = StreamRecords.newRecord()
                    .in(props.eventsStream())
                    .ofMap(fields);
            redis.opsForStream().add(record);
        }

        if (!pending.isEmpty()) {
            jdbc.sql("update outbox_event set published_at = now() where id in (:ids)")
                    .param("ids", pending.stream().map(PendingEvent::id).toList())
                    .update();
            log.debug("relayed {} outbox events", pending.size());
        }
        return pending.size();
    }
}
