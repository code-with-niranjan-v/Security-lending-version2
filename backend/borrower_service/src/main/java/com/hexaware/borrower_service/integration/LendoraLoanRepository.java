package com.hexaware.borrower_service.integration;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LendoraLoanRepository extends JpaRepository<LendoraLoan, Long> {
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select loan from LendoraLoan loan where loan.reservationId = :reservationId")
  Optional<LendoraLoan> findLocked(@Param("reservationId") long reservationId);
}
