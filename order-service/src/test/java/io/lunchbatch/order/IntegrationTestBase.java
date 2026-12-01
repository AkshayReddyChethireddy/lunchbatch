package io.lunchbatch.order;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Boots the full app against real Postgres and Redis (DB_URL / REDIS_HOST env vars; CI provides
 * both as service containers) and talks to it over HTTP via MockMvc.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTestBase.ClockOverride.class)
public abstract class IntegrationTestBase {

    @TestConfiguration
    static class ClockOverride {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }
    }

    @Autowired
    protected MockMvc mvc;
    @Autowired
    protected ObjectMapper json;
    @Autowired
    protected MutableClock clock;

    @BeforeEach
    void resetClock() {
        clock.reset();
    }

    protected JsonNode postJson(String path, Object body, int expectedStatus) throws Exception {
        String res = mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().is(expectedStatus))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(res);
    }

    /** Creates a restaurant with two dishes and returns {restaurantId, item1, item2}. */
    protected long[] createRestaurant() throws Exception {
        JsonNode r = postJson("/api/restaurants", Map.of(
                "name", "Tawla " + UUID.randomUUID(),
                "cuisine", "Mediterranean",
                "menu", java.util.List.of(
                        Map.of("name", "Chicken Shawarma Bowl", "priceCents", 1450),
                        Map.of("name", "Falafel Wrap", "priceCents", 1250))), 201);
        return new long[]{r.get("id").asLong(), r.get("menu").get(0).get("id").asLong(),
                r.get("menu").get(1).get("id").asLong()};
    }

    protected long createDrop(long restaurantId, int capacity) throws Exception {
        Instant cutoff = clock.instant().plus(Duration.ofHours(2));
        JsonNode d = postJson("/api/drops", Map.of(
                "company", "Acme",
                "officeAddress", "1 Market St, San Francisco",
                "restaurantId", restaurantId,
                "deliveryDate", LocalDate.ofInstant(cutoff, ZoneOffset.UTC).toString(),
                "cutoffAt", cutoff.toString(),
                "capacity", capacity), 201);
        return d.get("id").asLong();
    }

    protected static String newKey() {
        return UUID.randomUUID().toString();
    }
}
