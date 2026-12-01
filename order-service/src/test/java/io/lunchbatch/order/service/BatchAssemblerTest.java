package io.lunchbatch.order.service;

import io.lunchbatch.order.domain.LunchDrop;
import io.lunchbatch.order.domain.LunchOrder;
import io.lunchbatch.order.domain.MenuItem;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BatchAssemblerTest {

    private static <T> T withId(T entity, long id) {
        ReflectionTestUtils.setField(entity, "id", id);
        return entity;
    }

    @Test
    void aggregatesPrepListAndEmitsOneLabelPerMeal() {
        LunchDrop drop = withId(new LunchDrop("Acme", "1 Market St", 9L, LocalDate.of(2026, 12, 2),
                Instant.parse("2026-12-02T17:00:00Z"), 100), 3L);
        MenuItem bowl = withId(new MenuItem(9L, "Shawarma Bowl", 1450), 10L);
        MenuItem wrap = withId(new MenuItem(9L, "Falafel Wrap", 1250), 11L);

        LunchOrder zoe = withId(new LunchOrder(3L, "zoe@acme.com", "k1"), 2L);
        zoe.addLine(bowl, 1);
        zoe.addLine(wrap, 1);
        LunchOrder amir = withId(new LunchOrder(3L, "amir@acme.com", "k2"), 1L);
        amir.addLine(bowl, 2);

        var payload = BatchAssembler.assemble(7L, drop, List.of(zoe, amir));

        assertThat(payload.mealCount()).isEqualTo(4);
        assertThat(payload.orderCount()).isEqualTo(2);
        assertThat(payload.totalCents()).isEqualTo(3 * 1450 + 1250);
        assertThat(payload.prepList()).containsExactly(
                new BatchAssembler.PrepItem(10L, "Shawarma Bowl", 3),
                new BatchAssembler.PrepItem(11L, "Falafel Wrap", 1));
        assertThat(payload.labels()).hasSize(4);
        assertThat(payload.labels().get(0).employeeEmail()).isEqualTo("amir@acme.com"); // sorted by email
    }

    @Test
    void emptyDropProducesEmptyBatch() {
        LunchDrop drop = withId(new LunchDrop("Acme", "1 Market St", 9L, LocalDate.of(2026, 12, 2),
                Instant.parse("2026-12-02T17:00:00Z"), 100), 3L);
        var payload = BatchAssembler.assemble(1L, drop, List.of());
        assertThat(payload.mealCount()).isZero();
        assertThat(payload.prepList()).isEmpty();
    }
}
