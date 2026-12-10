package com.hexaware.borrower_service.integration;

import jakarta.persistence.*;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "lendora_return", uniqueConstraints =
    @UniqueConstraint(columnNames = {"loan_id", "request_reference"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LendoraReturn {
  public enum Status { PENDING, SETTLED, REJECTED }

  @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long returnId;
  @Column(nullable = false) private long loanId;
  @Column(nullable = false, length = 80) private String requestReference;
  @Column(nullable = false) private long quantity;
  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16) private Status status;
  @Column(nullable = false) private Instant requestedAt;
  private Instant decidedAt;
  @Column(length = 500) private String decisionReference;

  LendoraReturn(long loanId, String requestReference, long quantity, Instant requestedAt) {
    this.loanId = loanId;
    this.requestReference = requestReference;
    this.quantity = quantity;
    this.requestedAt = requestedAt;
    this.status = Status.PENDING;
  }

  void decide(Status status, Instant occurredAt, String reference) {
    this.status = status;
    this.decidedAt = occurredAt;
    this.decisionReference = reference;
  }
}
