package com.hexaware.borrower_service.integration;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "lendora_loan")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LendoraLoan {
  public enum Status { SUBMITTED, APPROVED_PENDING_SETTLEMENT, SETTLED, REJECTED }
  public enum CollateralStatus { PLEDGE_PENDING, POSTED, REJECTED, RELEASED }

  @Id private Long reservationId;
  @Column(nullable = false) private long quantity;
  @Column(nullable = false, precision = 24, scale = 6) private BigDecimal cashCollateral;
  @Column(nullable = false, precision = 24, scale = 6)
  @org.hibernate.annotations.ColumnDefault("0")
  private BigDecimal releasedCash = BigDecimal.ZERO;
  private Instant maturityAt;
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 32) private Status status;
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16) private CollateralStatus collateralStatus;
  @Column(nullable = false) private long decisionVersion;
  @Column(nullable = false) private long collateralVersion;
  @Column(length = 500) private String reason;
  @Column(length = 500) private String collateralReason;

  LendoraLoan(long reservationId, long quantity, BigDecimal cashCollateral, Instant maturityAt) {
    this.reservationId = reservationId;
    this.quantity = quantity;
    this.cashCollateral = cashCollateral;
    this.maturityAt = maturityAt;
    this.status = Status.SUBMITTED;
    this.collateralStatus = CollateralStatus.PLEDGE_PENDING;
  }

  void decide(Status status, long version, String reason) {
    this.status = status;
    this.decisionVersion = version;
    this.reason = reason;
  }

  void release(BigDecimal amount, long version) {
    releasedCash = releasedCash.add(amount);
    collateralVersion = version;
    if (releasedCash.compareTo(cashCollateral) == 0) collateralStatus = CollateralStatus.RELEASED;
  }

  void collateral(CollateralStatus status, long version, String reason) {
    this.collateralStatus = status;
    this.collateralVersion = version;
    this.collateralReason = reason;
  }
}
