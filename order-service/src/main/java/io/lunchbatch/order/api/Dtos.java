package io.lunchbatch.order.api;

import io.lunchbatch.order.domain.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** Request/response shapes for the public REST API. */
public final class Dtos {

    private Dtos() {
    }

    public record CreateRestaurantRequest(
            @NotBlank String name,
            @NotBlank String cuisine,
            @NotEmpty List<@Valid MenuItemRequest> menu) {
    }

    public record MenuItemRequest(@NotBlank String name, @Positive int priceCents) {
    }

    public record MenuItemResponse(long id, String name, int priceCents, boolean active) {
        static MenuItemResponse from(MenuItem m) {
            return new MenuItemResponse(m.getId(), m.getName(), m.getPriceCents(), m.isActive());
        }
    }

    public record RestaurantResponse(long id, String name, String cuisine, List<MenuItemResponse> menu) {
        static RestaurantResponse from(Restaurant r, List<MenuItem> menu) {
            return new RestaurantResponse(r.getId(), r.getName(), r.getCuisine(),
                    menu.stream().map(MenuItemResponse::from).toList());
        }
    }

    public record CreateDropRequest(
            @NotBlank String company,
            @NotBlank String officeAddress,
            @NotNull Long restaurantId,
            @NotNull LocalDate deliveryDate,
            @NotNull Instant cutoffAt,
            @Positive @Max(2000) int capacity) {
    }

    public record DropResponse(long id, String company, String officeAddress, long restaurantId,
                               LocalDate deliveryDate, Instant cutoffAt, int capacity,
                               int reservedMeals, int remainingMeals, DropStatus status) {
        static DropResponse from(LunchDrop d) {
            return new DropResponse(d.getId(), d.getCompany(), d.getOfficeAddress(), d.getRestaurantId(),
                    d.getDeliveryDate(), d.getCutoffAt(), d.getCapacity(), d.getReservedMeals(),
                    d.remainingMeals(), d.getStatus());
        }
    }

    public record PlaceOrderRequest(
            @NotBlank @Email String employeeEmail,
            @NotEmpty @Size(max = 5) List<@Valid OrderLineRequest> items) {
    }

    public record OrderLineRequest(@NotNull Long menuItemId, @Min(1) @Max(5) int quantity) {
    }

    public record OrderLineResponse(long menuItemId, String name, int quantity, int unitPriceCents) {
    }

    public record OrderResponse(long id, long dropId, String employeeEmail, OrderStatus status,
                                int mealCount, int totalCents, Instant createdAt, List<OrderLineResponse> items) {
        static OrderResponse from(LunchOrder o) {
            return new OrderResponse(o.getId(), o.getDropId(), o.getEmployeeEmail(), o.getStatus(),
                    o.getMealCount(), o.getTotalCents(), o.getCreatedAt(),
                    o.getLines().stream().map(l -> new OrderLineResponse(
                            l.getMenuItemId(), l.getItemName(), l.getQuantity(), l.getUnitPriceCents())).toList());
        }
    }

    public record BatchResponse(long id, long dropId, int orderCount, int mealCount, int totalCents, Instant createdAt) {
        static BatchResponse from(Batch b) {
            return new BatchResponse(b.getId(), b.getDropId(), b.getOrderCount(), b.getMealCount(),
                    b.getTotalCents(), b.getCreatedAt());
        }
    }
}
