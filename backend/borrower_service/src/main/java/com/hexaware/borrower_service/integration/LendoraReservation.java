package com.hexaware.borrower_service.integration;

import jakarta.persistence.*;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "lendora_reservation")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LendoraReservation {
  public enum Status { REQUESTED, ACTIVE, REJECTED, EXPIRED, RELEASED }

  // Lendora permits one reservation per locate. Reuse the stable borrower locate ID.
  @Id private Long locateId;
  @Column(nullable = false) private long requestedQuantity;
  private Long approvedQuantity;
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16) private Status status;
  @Column(nullable = false) private long decisionVersion;
  @Column(nullable = false) private Instant expiresAt;
  @Column(length = 500) private String reason;

  LendoraReservation(long locateId, long quantity, Instant expiresAt) {
    this.locateId = locateId;
    this.requestedQuantity = quantity;
    this.expiresAt = expiresAt;
    this.status = Status.REQUESTED;
  }

  void decide(Status next, long version, Long approved, String reason) {
    this.status = next;
    this.decisionVersion = version;
    this.approvedQuantity = approved;
    this.reason = reason;
  }
}
