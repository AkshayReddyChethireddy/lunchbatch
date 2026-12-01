package io.lunchbatch.order.api;

import io.lunchbatch.order.api.Dtos.*;
import io.lunchbatch.order.service.BatchService;
import io.lunchbatch.order.service.ConflictException;
import io.lunchbatch.order.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@Validated
public class OrderController {

    private final OrderService orders;
    private final BatchService batches;

    public OrderController(OrderService orders, BatchService batches) {
        this.orders = orders;
        this.batches = batches;
    }

    /**
     * Places an order. Clients must send an {@code Idempotency-Key} header; retrying with the same
     * key returns the original order (200 + {@code Idempotent-Replayed: true}) instead of a duplicate.
     */
    @PostMapping("/drops/{dropId}/orders")
    public ResponseEntity<OrderResponse> placeOrder(
            @PathVariable long dropId,
            @RequestHeader("Idempotency-Key") @Pattern(regexp = "^[A-Za-z0-9_-]{8,64}$") String idempotencyKey,
            @Valid @RequestBody PlaceOrderRequest req) {
        var result = orders.placeOrder(dropId, req.employeeEmail(), idempotencyKey,
                req.items().stream().map(i -> new OrderService.LineRequest(i.menuItemId(), i.quantity())).toList());
        return ResponseEntity.status(result.replayed() ? HttpStatus.OK : HttpStatus.CREATED)
                .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
                .body(OrderResponse.from(result.order()));
    }

    @GetMapping("/orders/{id}")
    public OrderResponse getOrder(@PathVariable long id) {
        return OrderResponse.from(orders.getOrder(id));
    }

    @PostMapping("/orders/{id}/cancel")
    public OrderResponse cancelOrder(@PathVariable long id) {
        return OrderResponse.from(orders.cancelOrder(id));
    }

    /** Ops override: close ordering early and send the batch to the kitchen now. */
    @PostMapping("/drops/{dropId}/close")
    public BatchResponse closeDrop(@PathVariable long dropId) {
        return batches.closeDrop(dropId)
                .map(BatchResponse::from)
                .orElseThrow(() -> new ConflictException("ALREADY_BATCHED", "drop " + dropId + " is already closed"));
    }

    @GetMapping("/drops/{dropId}/batch")
    public BatchResponse getBatch(@PathVariable long dropId) {
        return BatchResponse.from(batches.getBatchForDrop(dropId));
    }
}
