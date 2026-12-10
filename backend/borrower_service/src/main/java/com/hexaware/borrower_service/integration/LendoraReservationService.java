package com.hexaware.borrower_service.integration;

import com.hexaware.borrower_service.entity.LocateRequest;
import com.hexaware.borrower_service.enums.LocateStatus;
import com.hexaware.borrower_service.exception.BorrowerException;
import com.hexaware.borrower_service.integration.LendoraReservation.Status;
import com.hexaware.borrower_service.kafka.event.EventEnvelope;
import com.hexaware.borrower_service.repository.LocateRequestRepository;
import com.hexaware.borrower_service.service.loan.LoanRequestSubmissionValidator;
import com.hexaware.borrower_service.service.messaging.OutgoingEventService;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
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
public class LendoraReservationService {
  private final LocateRequestRepository locates;
  private final LendoraReservationRepository reservations;
  private final LoanRequestSubmissionValidator validator;
  private final LendoraLocateMapping mapping;
  private final OutgoingEventService outgoing;
  private final Clock clock;

  public record Summary(long reservationId, Status status, long requestedQuantity,
                        Long approvedQuantity, Instant expiresAt, String reason) {}

  @Transactional(readOnly = true)
  public Summary get(Authentication authentication, String reference) {
    var locate = owned(authentication, reference);
    return reservations.findById(locate.getLocateId()).map(this::summary).orElse(null);
  }

  @Transactional
  public Summary submit(Authentication authentication, String reference, long quantity) {
    var owner = owned(authentication, reference);
    // Serialize retries and competing requests for the same locate.
    var locate = locates.findLockedByLocateId(owner.getLocateId()).orElseThrow();
    var existing = reservations.findById(locate.getLocateId());
    if (existing.isPresent()) {
      if (existing.get().getRequestedQuantity() != quantity) {
        throw BorrowerException.conflict("A reservation already exists for this locate with a different quantity");
      }
      return summary(existing.get());
    }
    var now = clock.instant();
    if (locate.getStatus() != LocateStatus.APPROVED || locate.getApprovedQuantity() == null
        || locate.getExpiryTime() == null || !locate.getExpiryTime().isAfter(now)) {
      throw BorrowerException.conflict("An approved, unexpired Lendora locate is required");
    }
    if (quantity <= 0 || quantity > locate.getApprovedQuantity()) {
      throw BorrowerException.invalid("Reservation quantity must be within the approved locate quantity");
    }
    var reservation = reservations.save(new LendoraReservation(locate.getLocateId(), quantity, locate.getExpiryTime()));
    var event = EventEnvelope.builder()
        .eventId(UUID.randomUUID().toString()).eventType("LENDORA_RESERVATION_REQUESTED")
        .schemaVersion(1).producerService("BORROWER").destinationService("CUSTODIAN")
        .correlationId(reference).aggregateReference(reference).aggregateVersion(0L)
        .occurredAt(now).senderOrganizationReference(mapping.borrowerReference())
        .receiverOrganizationReference(mapping.custodianReference())
        .payload(Map.of("locateId", locate.getLocateId(), "quantity", quantity))
        .build();
    outgoing.enqueue("LENDORA_RESERVATION", event);
    return summary(reservation);
  }

  @Transactional
  public void apply(JsonNode message, Status next) {
    long referenceId = message.path("referenceId").asLong();
    long version = message.path("version").asLong();
    var reservation = reservations.findLocked(referenceId)
        .orElseThrow(() -> new IllegalArgumentException("Unknown Lendora reservation " + referenceId));
    boolean restored = "RESERVATION_UPDATED".equals(message.path("type").asText());
    Long approved = switch (next) {
      case ACTIVE -> restored ? reservation.getApprovedQuantity() : Long.valueOf(message.path("data").path("quantity").asLong());
      case EXPIRED, RELEASED -> reservation.getApprovedQuantity();
      default -> null;
    };
    String reason = next == Status.REJECTED ? message.path("data").path("reason").asText() : null;
    if (version > 0 && version < reservation.getDecisionVersion()) return;
    if (version > 0 && version == reservation.getDecisionVersion()) {
      if (next == reservation.getStatus() && Objects.equals(approved, reservation.getApprovedQuantity())
          && Objects.equals(reason, reservation.getReason())) return;
      throw new IllegalArgumentException("Conflicting Lendora reservation decision");
    }
    boolean valid = switch (next) {
      case ACTIVE -> restored
          ? reservation.getStatus() == Status.ACTIVE && approved != null
              && "ACTIVE".equals(message.path("data").path("status").asText())
              && message.path("data").path("remainingQuantity").asLong() == approved
          : reservation.getStatus() == Status.REQUESTED && approved > 0
              && approved <= reservation.getRequestedQuantity();
      case REJECTED -> reservation.getStatus() == Status.REQUESTED && !reason.isBlank() && reason.length() <= 500;
      case EXPIRED, RELEASED -> reservation.getStatus() == Status.ACTIVE;
      default -> false;
    };
    if (!valid || version != reservation.getDecisionVersion() + 1) {
      throw new IllegalArgumentException("Invalid Lendora reservation status or version");
    }
    reservation.decide(next, version, approved, reason);
  }

  LocateRequest owned(Authentication authentication, String reference) {
    var borrower = validator.requireBorrower(authentication);
    var locate = locates.findByLocateReferenceAndBorrowerOrganizationReference(
        reference, borrower.getOrganizationReference()).orElseThrow(() -> BorrowerException.missing("Locate not found"));
    if (!mapping.borrowerReference().equals(locate.getBorrowerOrganizationReference())
        || !mapping.custodianReference().equals(locate.getCustodianOrganizationReference())
        || !mapping.mslaReference().equals(locate.getMslaReference())
        || !mapping.securities().containsKey(locate.getSecurityIsin())) {
      throw BorrowerException.missing("Locate is not mapped to Lendora");
    }
    return locate;
  }

  private Summary summary(LendoraReservation row) {
    var status = row.getStatus();
    if ((status == Status.ACTIVE || status == Status.REQUESTED) && !row.getExpiresAt().isAfter(clock.instant())) {
      status = Status.EXPIRED;
    }
    return new Summary(row.getLocateId(), status, row.getRequestedQuantity(), row.getApprovedQuantity(),
        row.getExpiresAt(), row.getReason());
  }
}
