package io.lunchbatch.order.domain;

import jakarta.persistence.*;

import java.time.Instant;
import java.time.LocalDate;

@Entity
@Table(name = "lunch_drop")
public class LunchDrop {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private String company;
    private String officeAddress;
    private Long restaurantId;
    private LocalDate deliveryDate;
    private Instant cutoffAt;
    private int capacity;
    private int reservedMeals;
    @Enumerated(EnumType.STRING)
    private DropStatus status = DropStatus.OPEN;
    @Version
    private long version;
    private Instant createdAt = Instant.now();

    protected LunchDrop() {
    }

    public LunchDrop(String company, String officeAddress, Long restaurantId,
                     LocalDate deliveryDate, Instant cutoffAt, int capacity) {
        this.company = company;
        this.officeAddress = officeAddress;
        this.restaurantId = restaurantId;
        this.deliveryDate = deliveryDate;
        this.cutoffAt = cutoffAt;
        this.capacity = capacity;
    }

    public boolean acceptsOrdersAt(Instant now) {
        return status == DropStatus.OPEN && now.isBefore(cutoffAt);
    }

    public int remainingMeals() {
        return capacity - reservedMeals;
    }

    public void reserve(int meals) {
        if (meals > remainingMeals()) {
            throw new IllegalStateException("capacity exceeded");
        }
        reservedMeals += meals;
    }

    public void release(int meals) {
        reservedMeals = Math.max(0, reservedMeals - meals);
    }

    public void markBatched() {
        status = DropStatus.BATCHED;
    }

    public Long getId() { return id; }
    public String getCompany() { return company; }
    public String getOfficeAddress() { return officeAddress; }
    public Long getRestaurantId() { return restaurantId; }
    public LocalDate getDeliveryDate() { return deliveryDate; }
    public Instant getCutoffAt() { return cutoffAt; }
    public int getCapacity() { return capacity; }
    public int getReservedMeals() { return reservedMeals; }
    public DropStatus getStatus() { return status; }
}
