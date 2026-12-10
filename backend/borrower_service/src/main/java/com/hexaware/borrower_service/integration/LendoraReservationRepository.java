package com.hexaware.borrower_service.integration;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LendoraReservationRepository extends JpaRepository<LendoraReservation, Long> {
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select reservation from LendoraReservation reservation where reservation.locateId = :locateId")
  Optional<LendoraReservation> findLocked(@Param("locateId") long locateId);
}
