package com.hexaware.borrower_service.repository;

import com.hexaware.borrower_service.entity.OutboxEvent;
import com.hexaware.borrower_service.enums.OutboxEventStatus;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {
  Optional<OutboxEvent> findByEventTypeAndCorrelationIdAndAggregateReference(
      String eventType, String correlationId, String aggregateReference);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  Optional<OutboxEvent> findLockedByEventTypeAndCorrelationIdAndAggregateReference(
      String eventType, String correlationId, String aggregateReference);

  long countByStatus(OutboxEventStatus status);
}
