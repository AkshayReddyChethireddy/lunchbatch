package io.lunchbatch.order.service;

import io.lunchbatch.order.domain.*;
import io.lunchbatch.order.outbox.OutboxWriter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class OrderService {

    public static final int MAX_MEALS_PER_ORDER = 5;

    public record LineRequest(long menuItemId, int quantity) {
    }

    /** {@code replayed} is true when an earlier request with the same idempotency key already created it. */
    public record PlacementResult(LunchOrder order, boolean replayed) {
    }

    private final LunchDropRepository drops;
    private final LunchOrderRepository orders;
    private final MenuItemRepository menuItems;
    private final OutboxWriter outbox;
    private final IdempotencyGuard idempotency;
    private final TransactionTemplate tx;
    private final Clock clock;

    public OrderService(LunchDropRepository drops, LunchOrderRepository orders, MenuItemRepository menuItems,
                        OutboxWriter outbox, IdempotencyGuard idempotency, TransactionTemplate tx, Clock clock) {
        this.drops = drops;
        this.orders = orders;
        this.menuItems = menuItems;
        this.outbox = outbox;
        this.idempotency = idempotency;
        this.tx = tx;
        this.clock = clock;
    }

    public PlacementResult placeOrder(long dropId, String employeeEmail, String idempotencyKey, List<LineRequest> lines) {
        String email = employeeEmail.trim().toLowerCase();

        if (idempotency.claim(email, idempotencyKey) instanceof IdempotencyGuard.AlreadyCompleted done) {
            return new PlacementResult(getOrder(done.orderId()), true);
        }

        try {
            PlacementResult result = tx.execute(status -> placeInTransaction(dropId, email, idempotencyKey, lines));
            idempotency.complete(email, idempotencyKey, result.order().getId());
            return result;
        } catch (DataIntegrityViolationException race) {
            // Redis key was lost and a concurrent duplicate won the unique constraint: return its order.
            idempotency.release(email, idempotencyKey);
            LunchOrder winner = orders.findByEmployeeEmailAndIdempotencyKey(email, idempotencyKey).orElseThrow(() -> race);
            return new PlacementResult(winner, true);
        } catch (RuntimeException e) {
            idempotency.release(email, idempotencyKey);
            throw e;
        }
    }

    private PlacementResult placeInTransaction(long dropId, String email, String idempotencyKey, List<LineRequest> lines) {
        var existing = orders.findByEmployeeEmailAndIdempotencyKey(email, idempotencyKey);
        if (existing.isPresent()) {
            return new PlacementResult(existing.get(), true);
        }

        int requestedMeals = lines.stream().mapToInt(LineRequest::quantity).sum();
        if (requestedMeals > MAX_MEALS_PER_ORDER) {
            throw new InvalidRequestException("an order may contain at most " + MAX_MEALS_PER_ORDER + " meals");
        }

        // Pessimistic row lock: concurrent orders for the same drop queue here, so the capacity
        // check-and-reserve below can never oversell.
        LunchDrop drop = drops.findByIdForUpdate(dropId)
                .orElseThrow(() -> new NotFoundException("drop " + dropId + " not found"));
        if (!drop.acceptsOrdersAt(Instant.now(clock))) {
            throw new ConflictException("CUTOFF_PASSED", "ordering for this drop closed at " + drop.getCutoffAt());
        }
        if (requestedMeals > drop.remainingMeals()) {
            throw new ConflictException("SOLD_OUT",
                    "only " + drop.remainingMeals() + " meals left for this drop");
        }

        Map<Long, MenuItem> menu = menuItems.findAllById(lines.stream().map(LineRequest::menuItemId).toList())
                .stream().collect(Collectors.toMap(MenuItem::getId, Function.identity()));

        LunchOrder order = new LunchOrder(dropId, email, idempotencyKey);
        for (LineRequest line : lines) {
            MenuItem item = menu.get(line.menuItemId());
            if (item == null || !item.isActive() || !item.getRestaurantId().equals(drop.getRestaurantId())) {
                throw new InvalidRequestException("menu item " + line.menuItemId() + " is not available for this drop");
            }
            order.addLine(item, line.quantity());
        }

        drop.reserve(order.getMealCount());
        orders.saveAndFlush(order);

        outbox.append("order", order.getId(), "OrderPlaced", Map.of(
                "orderId", order.getId(),
                "dropId", dropId,
                "employeeEmail", email,
                "mealCount", order.getMealCount(),
                "totalCents", order.getTotalCents()));
        return new PlacementResult(order, false);
    }

    public LunchOrder cancelOrder(long orderId) {
        return tx.execute(status -> {
            LunchOrder order = orders.findWithLinesById(orderId)
                    .orElseThrow(() -> new NotFoundException("order " + orderId + " not found"));
            if (order.getStatus() == OrderStatus.CANCELLED) {
                return order;
            }
            LunchDrop drop = drops.findByIdForUpdate(order.getDropId()).orElseThrow();
            if (!drop.acceptsOrdersAt(Instant.now(clock))) {
                throw new ConflictException("CUTOFF_PASSED", "orders can no longer be cancelled for this drop");
            }
            order.cancel();
            drop.release(order.getMealCount());
            outbox.append("order", order.getId(), "OrderCancelled", Map.of(
                    "orderId", order.getId(), "dropId", drop.getId(),
                    "mealCount", order.getMealCount(), "totalCents", order.getTotalCents()));
            return order;
        });
    }

    public LunchOrder getOrder(long orderId) {
        return tx.execute(status -> orders.findWithLinesById(orderId)
                .orElseThrow(() -> new NotFoundException("order " + orderId + " not found")));
    }
}
