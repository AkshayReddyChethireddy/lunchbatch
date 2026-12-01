package io.lunchbatch.order.domain;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface LunchDropRepository extends JpaRepository<LunchDrop, Long> {

    /** Row lock that serialises capacity checks for a single drop. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from LunchDrop d where d.id = :id")
    Optional<LunchDrop> findByIdForUpdate(@Param("id") Long id);

    /**
     * Lock a drop for batching, skipping it if another replica already holds it.
     * Lets several order-service replicas run the cutoff job without double-batching.
     */
    @Query(value = "select * from lunch_drop where id = :id and status = 'OPEN' for update skip locked",
            nativeQuery = true)
    Optional<LunchDrop> lockOpenForBatching(@Param("id") Long id);

    @Query(value = "select id from lunch_drop where status = 'OPEN' and cutoff_at <= :now order by cutoff_at limit :limit",
            nativeQuery = true)
    List<Long> findDueForBatching(@Param("now") Instant now, @Param("limit") int limit);
}
