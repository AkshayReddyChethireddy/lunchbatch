package io.lunchbatch.order.service;

import io.lunchbatch.order.domain.LunchDrop;
import io.lunchbatch.order.domain.LunchOrder;
import io.lunchbatch.order.domain.OrderLine;

import java.time.LocalDate;
import java.util.*;

/**
 * Pure function that turns the orders for a drop into the payload the kitchen and the dispatch
 * worker need: one aggregated prep list for the restaurant plus one label per individually packed meal.
 */
public final class BatchAssembler {

    private BatchAssembler() {
    }

    public record PrepItem(long menuItemId, String name, int quantity) {
    }

    public record MealLabel(long orderId, String employeeEmail, String itemName, int seq) {
    }

    public record BatchPayload(long batchId, long dropId, String company, String officeAddress,
                               long restaurantId, LocalDate deliveryDate, int orderCount, int mealCount,
                               int totalCents, List<PrepItem> prepList, List<MealLabel> labels) {
    }

    public static BatchPayload assemble(long batchId, LunchDrop drop, List<LunchOrder> orders) {
        Map<Long, PrepItem> prep = new TreeMap<>();
        List<MealLabel> labels = new ArrayList<>();
        int meals = 0;
        int total = 0;

        List<LunchOrder> sorted = new ArrayList<>(orders);
        sorted.sort(Comparator.comparing(LunchOrder::getEmployeeEmail).thenComparing(LunchOrder::getId));

        for (LunchOrder order : sorted) {
            total += order.getTotalCents();
            int seq = 1;
            for (OrderLine line : order.getLines()) {
                prep.merge(line.getMenuItemId(),
                        new PrepItem(line.getMenuItemId(), line.getItemName(), line.getQuantity()),
                        (a, b) -> new PrepItem(a.menuItemId(), a.name(), a.quantity() + b.quantity()));
                for (int i = 0; i < line.getQuantity(); i++) {
                    labels.add(new MealLabel(order.getId(), order.getEmployeeEmail(), line.getItemName(), seq++));
                }
                meals += line.getQuantity();
            }
        }

        return new BatchPayload(batchId, drop.getId(), drop.getCompany(), drop.getOfficeAddress(),
                drop.getRestaurantId(), drop.getDeliveryDate(), orders.size(), meals, total,
                List.copyOf(prep.values()), labels);
    }
}
