package com.hexaware.borrower_service.integration;

import com.hexaware.borrower_service.exception.BorrowerException;
import com.hexaware.borrower_service.integration.LendoraLoan.CollateralStatus;
import com.hexaware.borrower_service.integration.LendoraLoan.Status;
import com.hexaware.borrower_service.kafka.event.EventEnvelope;
import com.hexaware.borrower_service.service.messaging.OutgoingEventService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lendora-locate.enabled", havingValue = "true")
public class LendoraLoanService {
  private final LendoraReservationService reservations;
  private final LendoraReservationRepository reservationRows;
  private final LendoraLoanRepository loans;
  private final LendoraLocateMapping mapping;
  private final OutgoingEventService outgoing;
  private final Clock clock;

  public record Summary(long loanId, Status status, long quantity, BigDecimal cashCollateral,
                        CollateralStatus collateralStatus, BigDecimal releasedCash, Instant maturityAt, String reason,
                        String collateralReason) {}

  @Transactional(readOnly = true)
  public Summary get(Authentication authentication, String reference) {
    long id = reservations.owned(authentication, reference).getLocateId();
    return loans.findById(id).map(this::summary).orElse(null);
  }

  @Transactional
  public Summary submit(Authentication authentication, String reference, long quantity,
                        BigDecimal cash, Instant maturity) {
    long id = reservations.owned(authentication, reference).getLocateId();
    var reservation = reservationRows.findLocked(id)
        .orElseThrow(() -> BorrowerException.conflict("An active reservation is required"));
    Instant maturityAt = maturity == null ? null : maturity.truncatedTo(ChronoUnit.MICROS);
    if (cash == null || cash.signum() <= 0 || cash.scale() > 6 || cash.precision() - cash.scale() > 18
        || quantity <= 0) {
      throw BorrowerException.invalid("Provide a positive whole quantity and positive cash collateral");
    }
    var prior = loans.findById(id);
    if (prior.isPresent()) {
      var loan = prior.get();
      if (loan.getQuantity() != quantity || cash.compareTo(loan.getCashCollateral()) != 0
          || !Objects.equals(maturityAt, loan.getMaturityAt())) {
        throw BorrowerException.conflict("A loan request already exists for this reservation with different terms");
      }
      return summary(loan);
    }
    Instant now = clock.instant();
    if (reservation.getStatus() != LendoraReservation.Status.ACTIVE
        || !reservation.getExpiresAt().isAfter(now)
        || reservation.getApprovedQuantity() == null || quantity > reservation.getApprovedQuantity()) {
      throw BorrowerException.conflict("Loan quantity must be covered by an active, unexpired reservation");
    }
    if (maturityAt != null && !maturityAt.isAfter(now)) {
      throw BorrowerException.invalid("Loan maturity must be in the future");
    }

    var loan = loans.save(new LendoraLoan(id, quantity, cash, maturityAt));
    var payload = new LinkedHashMap<String, Object>();
    payload.put("reservationId", id);
    payload.put("quantity", quantity);
    payload.put("cashCollateral", cash);
    if (maturityAt != null) payload.put("maturityAt", maturityAt.toString());
    var event = EventEnvelope.builder()
        .eventId(UUID.randomUUID().toString()).eventType("LENDORA_LOAN_REQUESTED")
        .schemaVersion(1).producerService("BORROWER").destinationService("CUSTODIAN")
        .correlationId(reference).aggregateReference(reference).aggregateVersion(0L)
        .occurredAt(now).senderOrganizationReference(mapping.borrowerReference())
        .receiverOrganizationReference(mapping.custodianReference()).payload(payload).build();
    outgoing.enqueue("LENDORA_LOAN", event);
    return summary(loan);
  }

  @Transactional
  public void applyLoan(JsonNode confirmation, Status next) {
    var loan = locked(confirmation);
    long version = confirmation.path("version").asLong();
    String reason = reason(confirmation, next == Status.REJECTED);
    if (version > 0 && version < loan.getDecisionVersion()) return;
    if (version > 0 && version == loan.getDecisionVersion()
        && next == loan.getStatus() && Objects.equals(reason, loan.getReason())) return;
    var current = loan.getStatus();
    boolean valid = switch (next) {
      case APPROVED_PENDING_SETTLEMENT, REJECTED -> current == Status.SUBMITTED;
      case SETTLED -> current == Status.APPROVED_PENDING_SETTLEMENT || current == Status.SUBMITTED;
      default -> false;
    };
    if (!valid || version != loan.getDecisionVersion() + 1) {
      throw new IllegalArgumentException("Invalid Lendora loan status or version");
    }
    loan.decide(next, version, reason);
  }

  @Transactional
  public void applyCollateral(JsonNode confirmation, CollateralStatus next) {
    var loan = locked(confirmation);
    long version = confirmation.path("version").asLong();
    String reason = reason(confirmation, next == CollateralStatus.REJECTED);
    if (version > 0 && version < loan.getCollateralVersion()) return;
    if (version > 0 && version == loan.getCollateralVersion()
        && next == loan.getCollateralStatus() && Objects.equals(reason, loan.getCollateralReason())) return;
    if (loan.getCollateralStatus() != CollateralStatus.PLEDGE_PENDING || version != 1
        || next == CollateralStatus.PLEDGE_PENDING) {
      throw new IllegalArgumentException("Invalid Lendora collateral status or version");
    }
    loan.collateral(next, version, reason);
  }

  @Transactional
  public void applyCollateralRelease(JsonNode confirmation) {
    var loan = locked(confirmation);
    long version = confirmation.path("version").asLong();
    if (version > 0 && version <= loan.getCollateralVersion()) return;
    var field = confirmation.path("data").path("cashAmount");
    var amount = field.isNumber() ? field.decimalValue() : BigDecimal.ZERO;
    if (version != loan.getCollateralVersion() + 1
        || loan.getCollateralStatus() != CollateralStatus.POSTED || amount.signum() <= 0
        || loan.getReleasedCash().add(amount).compareTo(loan.getCashCollateral()) > 0) {
      throw new IllegalArgumentException("Invalid Lendora cash collateral release");
    }
    loan.release(amount, version);
  }

  private LendoraLoan locked(JsonNode confirmation) {
    long id = confirmation.path("referenceId").asLong();
    return loans.findLocked(id).orElseThrow(() -> new IllegalArgumentException("Unknown Lendora loan " + id));
  }

  private String reason(JsonNode confirmation, boolean rejected) {
    if (!rejected) return null;
    String reason = confirmation.path("data").path("reason").asText();
    if (reason.isBlank() || reason.length() > 500) {
      throw new IllegalArgumentException("Invalid Lendora rejection reason");
    }
    return reason;
  }

  private Summary summary(LendoraLoan row) {
    return new Summary(row.getReservationId(), row.getStatus(), row.getQuantity(), row.getCashCollateral(),
        row.getCollateralStatus(), row.getReleasedCash(), row.getMaturityAt(), row.getReason(), row.getCollateralReason());
  }
}
