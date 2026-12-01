package io.lunchbatch.order.domain;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LunchOrderRepository extends JpaRepository<LunchOrder, Long> {

    @EntityGraph(attributePaths = "lines")
    Optional<LunchOrder> findWithLinesById(Long id);

    @EntityGraph(attributePaths = "lines")
    Optional<LunchOrder> findByEmployeeEmailAndIdempotencyKey(String employeeEmail, String idempotencyKey);

    @EntityGraph(attributePaths = "lines")
    List<LunchOrder> findByDropIdAndStatusOrderById(Long dropId, OrderStatus status);
}
