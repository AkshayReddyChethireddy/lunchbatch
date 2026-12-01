package io.lunchbatch.order;

import io.lunchbatch.order.service.ConflictException;
import io.lunchbatch.order.service.OrderService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class ConcurrencyIntegrationTest extends IntegrationTestBase {

    @Autowired
    OrderService orders;

    @Test
    void concurrentOrdersNeverOversellADrop() throws Exception {
        long[] r = createRestaurant();
        int capacity = 10;
        long dropId = createDrop(r[0], capacity);

        int attempts = 40;
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger placed = new AtomicInteger();
        AtomicInteger soldOut = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();

        for (int i = 0; i < attempts; i++) {
            int n = i;
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    orders.placeOrder(dropId, "emp" + n + "@acme.com", newKey(),
                            List.of(new OrderService.LineRequest(r[1], 1)));
                    placed.incrementAndGet();
                } catch (ConflictException e) {
                    assertThat(e.getCode()).isEqualTo("SOLD_OUT");
                    soldOut.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertThat(placed.get()).isEqualTo(capacity);
        assertThat(soldOut.get()).isEqualTo(attempts - capacity);
        mvc.perform(get("/api/drops/{id}", dropId))
                .andExpect(jsonPath("$.reservedMeals").value(capacity))
                .andExpect(jsonPath("$.remainingMeals").value(0));
    }

    @Test
    void concurrentRetriesWithOneKeyCreateExactlyOneOrder() throws Exception {
        long[] r = createRestaurant();
        long dropId = createDrop(r[0], 50);
        String key = newKey();

        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch start = new CountDownLatch(1);
        ConcurrentLinkedQueue<Long> ids = new ConcurrentLinkedQueue<>();
        AtomicInteger inFlightRejections = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    ids.add(orders.placeOrder(dropId, "same@acme.com", key,
                            List.of(new OrderService.LineRequest(r[1], 1))).order().getId());
                } catch (ConflictException e) {
                    assertThat(e.getCode()).isEqualTo("REQUEST_IN_PROGRESS");
                    inFlightRejections.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(30, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertThat(ids).isNotEmpty();
        assertThat(ids.stream().distinct().count()).isEqualTo(1);
        assertThat(ids.size() + inFlightRejections.get()).isEqualTo(8);
        mvc.perform(get("/api/drops/{id}", dropId)).andExpect(jsonPath("$.reservedMeals").value(1));
    }
}
