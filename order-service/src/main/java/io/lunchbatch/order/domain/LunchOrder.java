package io.lunchbatch.order.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "lunch_order")
public class LunchOrder {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private Long dropId;
    private String employeeEmail;
    private String idempotencyKey;
    @Enumerated(EnumType.STRING)
    private OrderStatus status = OrderStatus.PLACED;
    private int mealCount;
    private int totalCents;
    private Instant createdAt = Instant.now();

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("id")
    private List<OrderLine> lines = new ArrayList<>();

    protected LunchOrder() {
    }

    public LunchOrder(Long dropId, String employeeEmail, String idempotencyKey) {
        this.dropId = dropId;
        this.employeeEmail = employeeEmail;
        this.idempotencyKey = idempotencyKey;
    }

    public void addLine(MenuItem item, int quantity) {
        lines.add(new OrderLine(this, item.getId(), item.getName(), quantity, item.getPriceCents()));
        mealCount += quantity;
        totalCents += quantity * item.getPriceCents();
    }

    public void cancel() {
        status = OrderStatus.CANCELLED;
    }

    public Long getId() { return id; }
    public Long getDropId() { return dropId; }
    public String getEmployeeEmail() { return employeeEmail; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public OrderStatus getStatus() { return status; }
    public int getMealCount() { return mealCount; }
    public int getTotalCents() { return totalCents; }
    public Instant getCreatedAt() { return createdAt; }
    public List<OrderLine> getLines() { return lines; }
}
