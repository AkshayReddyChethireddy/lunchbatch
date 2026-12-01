package io.lunchbatch.order.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Appends a domain event to the outbox table. Must run inside the caller's transaction so the
 * event is committed atomically with the state change it describes (no dual-write problem).
 */
@Component
public class OutboxWriter {

    private final JdbcClient jdbc;
    private final ObjectMapper mapper;

    public OutboxWriter(JdbcClient jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public UUID append(String aggregateType, Object aggregateId, String eventType, Object payload) {
        UUID eventId = UUID.randomUUID();
        String json;
        try {
            json = mapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("event payload not serialisable", e);
        }
        jdbc.sql("""
                        insert into outbox_event (event_id, aggregate_type, aggregate_id, event_type, payload)
                        values (:eventId, :aggregateType, :aggregateId, :eventType, cast(:payload as jsonb))
                        """)
                .param("eventId", eventId)
                .param("aggregateType", aggregateType)
                .param("aggregateId", String.valueOf(aggregateId))
                .param("eventType", eventType)
                .param("payload", json)
                .update();
        return eventId;
    }
}
