package dev.agentrelay.repository;

import dev.agentrelay.domain.NodeStatus;
import dev.agentrelay.domain.TaskNodeEntity;
import dev.agentrelay.domain.TaskStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface TaskNodeRepository extends JpaRepository<TaskNodeEntity, String> {
    interface Candidate {
        String getNodeId();
        String getTaskId();
    }

    List<TaskNodeEntity> findByTaskIdOrderByCreatedAtAscIdAsc(String taskId);
    long countByTaskIdAndStatus(String taskId, NodeStatus status);

    @Query("""
            select n.id as nodeId, n.task.id as taskId from TaskNodeEntity n
            where n.status = :status and n.availableAt <= :now
              and n.nodeType in :supportedTypes and n.task.status in :taskStatuses
            order by n.task.createdAt asc, n.task.id asc, n.id asc
            """)
    List<Candidate> findClaimCandidates(@Param("status") NodeStatus status,
                                        @Param("now") Instant now,
                                        @Param("supportedTypes") Collection<String> supportedTypes,
                                        @Param("taskStatuses") Collection<TaskStatus> taskStatuses);

    @Query("""
            select n.id as nodeId, n.task.id as taskId from TaskNodeEntity n
            where n.status = :status and n.leaseExpiresAt is not null and n.leaseExpiresAt <= :now
            order by n.task.id asc, n.id asc
            """)
    List<Candidate> findExpiredCandidates(@Param("status") NodeStatus status,
                                          @Param("now") Instant now,
                                          Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select n from TaskNodeEntity n where n.id = :id")
    Optional<TaskNodeEntity> findLockedById(@Param("id") String id);
}
