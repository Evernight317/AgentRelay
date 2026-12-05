package dev.agentrelay.repository;

import dev.agentrelay.domain.ToolCallEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface ToolCallRepository extends JpaRepository<ToolCallEntity, String> {
    Optional<ToolCallEntity> findByNodeIdAndCallKey(String nodeId, String callKey);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ToolCallEntity c where c.id = :id")
    Optional<ToolCallEntity> findLockedById(@Param("id") String id);
}
