package io.lunchbatch.order;

import com.fasterxml.jackson.databind.JsonNode;
import io.lunchbatch.order.config.LunchbatchProperties;
import io.lunchbatch.order.outbox.OutboxRelay;
import io.lunchbatch.order.service.CutoffScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class OrderFlowIntegrationTest extends IntegrationTestBase {

    @Autowired
    CutoffScheduler cutoffScheduler;
    @Autowired
    OutboxRelay outboxRelay;
    @Autowired
    StringRedisTemplate redis;
    @Autowired
    LunchbatchProperties props;
    @Autowired
    JdbcClient jdbc;

    private String order(long dropId, String key, String email, long itemId, int qty, int expectedStatus) throws Exception {
        return mvc.perform(post("/api/drops/{id}/orders", dropId)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "employeeEmail", email,
                                "items", List.of(Map.of("menuItemId", itemId, "quantity", qty))))))
                .andExpect(status().is(expectedStatus))
                .andReturn().getResponse().getContentAsString();
    }

    private JsonNode drop(long dropId) throws Exception {
        return json.readTree(mvc.perform(get("/api/drops/{id}", dropId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    @Test
    void retryWithSameIdempotencyKeyReturnsOriginalOrder() throws Exception {
        long[] r = createRestaurant();
        long dropId = createDrop(r[0], 20);
        String key = newKey();

        JsonNode first = json.readTree(order(dropId, key, "Priya@Acme.com", r[1], 2, 201));
        mvc.perform(post("/api/drops/{id}/orders", dropId)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("employeeEmail", "priya@acme.com",
                                "items", List.of(Map.of("menuItemId", r[1], "quantity", 2))))))
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "true"))
                .andExpect(jsonPath("$.id").value(first.get("id").asLong()));

        assertThat(first.get("employeeEmail").asText()).isEqualTo("priya@acme.com");
        assertThat(first.get("totalCents").asInt()).isEqualTo(2 * 1450);
        assertThat(drop(dropId).get("reservedMeals").asInt()).isEqualTo(2);
    }

    @Test
    void rejectsOversellUnknownItemsAndMissingKey() throws Exception {
        long[] r = createRestaurant();
        long[] other = createRestaurant();
        long dropId = createDrop(r[0], 3);

        order(dropId, newKey(), "a@acme.com", r[1], 2, 201);
        String soldOut = order(dropId, newKey(), "b@acme.com", r[2], 2, 409);
        assertThat(soldOut).contains("SOLD_OUT");

        String wrongRestaurant = order(dropId, newKey(), "c@acme.com", other[1], 1, 422);
        assertThat(wrongRestaurant).contains("not available");

        mvc.perform(post("/api/drops/{id}/orders", dropId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employeeEmail\":\"d@acme.com\",\"items\":[{\"menuItemId\":" + r[1] + ",\"quantity\":1}]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cancellingReleasesCapacity() throws Exception {
        long[] r = createRestaurant();
        long dropId = createDrop(r[0], 2);

        long orderId = json.readTree(order(dropId, newKey(), "a@acme.com", r[1], 2, 201)).get("id").asLong();
        order(dropId, newKey(), "b@acme.com", r[1], 1, 409);

        mvc.perform(post("/api/orders/{id}/cancel", orderId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(drop(dropId).get("remainingMeals").asInt()).isEqualTo(2);
        order(dropId, newKey(), "b@acme.com", r[1], 1, 201);
    }

    @Test
    void cutoffBatchesOrdersAndPublishesKitchenEventToRedisStream() throws Exception {
        long[] r = createRestaurant();
        long dropId = createDrop(r[0], 50);
        order(dropId, newKey(), "zoe@acme.com", r[1], 1, 201);
        order(dropId, newKey(), "amir@acme.com", r[1], 2, 201);
        long cancelled = json.readTree(order(dropId, newKey(), "sam@acme.com", r[2], 1, 201)).get("id").asLong();
        mvc.perform(post("/api/orders/{id}/cancel", cancelled)).andExpect(status().isOk());

        clock.advance(Duration.ofHours(3));
        assertThat(order(dropId, newKey(), "late@acme.com", r[1], 1, 409)).contains("CUTOFF_PASSED");

        assertThat(cutoffScheduler.batchDueDrops()).isGreaterThanOrEqualTo(1);
        assertThat(drop(dropId).get("status").asText()).isEqualTo("BATCHED");

        JsonNode batch = json.readTree(mvc.perform(get("/api/drops/{id}/batch", dropId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(batch.get("orderCount").asInt()).isEqualTo(2);
        assertThat(batch.get("mealCount").asInt()).isEqualTo(3);
        long batchId = batch.get("id").asLong();

        // Second run must not double-batch.
        mvc.perform(post("/api/drops/{id}/close", dropId)).andExpect(status().isConflict());

        // Drain the outbox (other tests may have left events too) and find our BatchCreated.
        while (outboxRelay.relayOnce() > 0) {
            // keep relaying
        }
        Long unpublished = jdbc.sql("select count(*) from outbox_event where published_at is null")
                .query(Long.class).single();
        assertThat(unpublished).isZero();

        List<MapRecord<String, Object, Object>> recent = redis.opsForStream().reverseRange(
                props.eventsStream(), Range.unbounded(), Limit.limit().count(200));
        MapRecord<String, Object, Object> event = recent.stream()
                .filter(rec -> "BatchCreated".equals(rec.getValue().get("eventType"))
                        && String.valueOf(batchId).equals(rec.getValue().get("aggregateId")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("BatchCreated not found in stream"));

        JsonNode payload = json.readTree((String) event.getValue().get("payload"));
        assertThat(payload.get("mealCount").asInt()).isEqualTo(3);
        assertThat(payload.get("labels")).hasSize(3);
        assertThat(payload.get("prepList").get(0).get("quantity").asInt()).isEqualTo(3);
        assertThat(payload.get("deliveryDate").isTextual()).isTrue();
    }
}
