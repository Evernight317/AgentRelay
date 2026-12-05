package dev.agentrelay.repository;

import dev.agentrelay.domain.ExecutionEventEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ExecutionEventRepository extends JpaRepository<ExecutionEventEntity, String> {
    List<ExecutionEventEntity> findByTaskIdAndEventSequenceGreaterThanOrderByEventSequenceAsc(
            String taskId, long eventSequence, Pageable pageable);
}
