package io.lunchbatch.order.domain;

import jakarta.persistence.*;

@Entity
@Table(name = "order_line")
public class OrderLine {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id")
    private LunchOrder order;
    private Long menuItemId;
    private String itemName;
    private int quantity;
    private int unitPriceCents;

    protected OrderLine() {
    }

    OrderLine(LunchOrder order, Long menuItemId, String itemName, int quantity, int unitPriceCents) {
        this.order = order;
        this.menuItemId = menuItemId;
        this.itemName = itemName;
        this.quantity = quantity;
        this.unitPriceCents = unitPriceCents;
    }

    public Long getMenuItemId() { return menuItemId; }
    public String getItemName() { return itemName; }
    public int getQuantity() { return quantity; }
    public int getUnitPriceCents() { return unitPriceCents; }
}
