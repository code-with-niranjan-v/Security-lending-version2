package com.hexaware.borrower_service.integration;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LendoraReturnRepository extends JpaRepository<LendoraReturn, Long> {
  List<LendoraReturn> findByLoanIdOrderByReturnIdDesc(long loanId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select item from LendoraReturn item where item.returnId = :id")
  Optional<LendoraReturn> findLocked(@Param("id") long id);
}
