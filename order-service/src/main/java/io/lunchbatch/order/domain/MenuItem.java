package io.lunchbatch.order.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "menu_item")
public class MenuItem {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    private Long restaurantId;
    private String name;
    private int priceCents;
    private boolean active = true;

    protected MenuItem() {
    }

    public MenuItem(Long restaurantId, String name, int priceCents) {
        this.restaurantId = restaurantId;
        this.name = name;
        this.priceCents = priceCents;
    }

    public Long getId() { return id; }
    public Long getRestaurantId() { return restaurantId; }
    public String getName() { return name; }
    public int getPriceCents() { return priceCents; }
    public boolean isActive() { return active; }
}
