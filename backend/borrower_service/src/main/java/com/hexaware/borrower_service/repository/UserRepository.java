package com.hexaware.borrower_service.repository;

import com.hexaware.borrower_service.entity.User;
import com.hexaware.borrower_service.enums.UserStatus;
import java.util.List;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface UserRepository extends JpaRepository<User, Long> {
  Optional<User> findByIdentityIssuerAndIdentitySubject(String issuer, String subject);

  boolean existsByEmailIgnoreCase(String email);

  Optional<User> findByEmailIgnoreCase(String email);

  @Query("select distinct user.organizationReference from User user where user.status = :status")
  List<String> findDistinctOrganizationReferencesByStatus(
      @org.springframework.data.repository.query.Param("status") UserStatus status);

  Optional<User> findFirstByOrganizationReferenceAndStatusOrderByUserIdAsc(
      String organizationReference, UserStatus status);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select user from User user where user.userId = :userId")
  Optional<User> findLockedByUserId(Long userId);
}
