package io.lunchbatch.order.service;

import io.lunchbatch.order.domain.*;
import io.lunchbatch.order.outbox.OutboxWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
public class BatchService {

    private static final Logger log = LoggerFactory.getLogger(BatchService.class);

    private final LunchDropRepository drops;
    private final LunchOrderRepository orders;
    private final BatchRepository batches;
    private final OutboxWriter outbox;

    public BatchService(LunchDropRepository drops, LunchOrderRepository orders,
                        BatchRepository batches, OutboxWriter outbox) {
        this.drops = drops;
        this.orders = orders;
        this.batches = batches;
        this.outbox = outbox;
    }

    /**
     * Closes an open drop and emits a single BatchCreated event for the kitchen.
     * Returns empty if the drop is already batched or another replica is batching it right now.
     */
    @Transactional
    public Optional<Batch> closeDrop(long dropId) {
        Optional<LunchDrop> locked = drops.lockOpenForBatching(dropId);
        if (locked.isEmpty()) {
            return Optional.empty();
        }
        LunchDrop drop = locked.get();
        List<LunchOrder> placed = orders.findByDropIdAndStatusOrderById(dropId, OrderStatus.PLACED);

        Batch batch = batches.save(new Batch(dropId, placed.size(),
                placed.stream().mapToInt(LunchOrder::getMealCount).sum(),
                placed.stream().mapToInt(LunchOrder::getTotalCents).sum()));
        drop.markBatched();

        outbox.append("batch", batch.getId(), "BatchCreated", BatchAssembler.assemble(batch.getId(), drop, placed));
        log.info("batched drop {} into batch {} ({} orders, {} meals)",
                dropId, batch.getId(), batch.getOrderCount(), batch.getMealCount());
        return Optional.of(batch);
    }

    @Transactional(readOnly = true)
    public Batch getBatchForDrop(long dropId) {
        return batches.findByDropId(dropId)
                .orElseThrow(() -> new NotFoundException("drop " + dropId + " has not been batched yet"));
    }
}
