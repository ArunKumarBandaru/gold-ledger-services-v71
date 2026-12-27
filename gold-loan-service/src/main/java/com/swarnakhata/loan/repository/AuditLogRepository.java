package com.swarnakhata.loan.repository;

import com.swarnakhata.loan.entity.AuditLog;
import org.springframework.data.jpa.repository.JpaRepository;
import java.time.LocalDateTime;
import java.util.List;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {
    List<AuditLog> findTop100ByOrderByPerformedAtDesc();

    List<AuditLog> findTop10ByOrderByPerformedAtDesc();

    List<AuditLog> findByActionTypeOrderByPerformedAtDesc(String actionType);

    List<AuditLog> findByPerformedAtGreaterThanEqualAndPerformedAtLessThanOrderByPerformedAtDesc(
            LocalDateTime from, LocalDateTime toExclusive);
}
