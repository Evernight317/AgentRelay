package dev.agentrelay.repository;

import dev.agentrelay.domain.OutboxEventEntity;
import dev.agentrelay.domain.OutboxStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, String> {
    List<OutboxEventEntity> findByStatusAndAvailableAtLessThanEqualOrderByCreatedAtAscIdAsc(
            OutboxStatus status, Instant now, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from OutboxEventEntity o where o.id = :id")
    Optional<OutboxEventEntity> findLockedById(@Param("id") String id);
}
