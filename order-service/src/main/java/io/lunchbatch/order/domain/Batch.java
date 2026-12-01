package io.lunchbatch.order.domain;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "batch")
public class Batch {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private Long dropId;
    private int orderCount;
    private int mealCount;
    private int totalCents;
    private Instant createdAt = Instant.now();

    protected Batch() {
    }

    public Batch(Long dropId, int orderCount, int mealCount, int totalCents) {
        this.dropId = dropId;
        this.orderCount = orderCount;
        this.mealCount = mealCount;
        this.totalCents = totalCents;
    }

    public Long getId() { return id; }
    public Long getDropId() { return dropId; }
    public int getOrderCount() { return orderCount; }
    public int getMealCount() { return mealCount; }
    public int getTotalCents() { return totalCents; }
    public Instant getCreatedAt() { return createdAt; }
}
