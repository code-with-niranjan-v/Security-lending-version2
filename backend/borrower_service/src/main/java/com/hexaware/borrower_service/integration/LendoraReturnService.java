package com.hexaware.borrower_service.integration;

import com.hexaware.borrower_service.exception.BorrowerException;
import com.hexaware.borrower_service.integration.LendoraReturn.Status;
import com.hexaware.borrower_service.kafka.event.EventEnvelope;
import com.hexaware.borrower_service.service.loan.LoanRequestSubmissionValidator;
import com.hexaware.borrower_service.service.messaging.OutgoingEventService;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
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
public class LendoraReturnService {
  private final LendoraReservationService reservations;
  private final LendoraLoanRepository loans;
  private final LendoraReturnRepository returns;
  private final LoanRequestSubmissionValidator validator;
  private final LendoraLocateMapping mapping;
  private final OutgoingEventService outgoing;
  private final Clock clock;

  public record Entry(long returnId, long quantity, Status status, Instant requestedAt,
                      Instant decidedAt, String decisionReference) {}
  public record Summary(long outstandingQuantity, long pendingQuantity, List<Entry> entries) {}

  @Transactional(readOnly = true)
  public Summary get(Authentication authentication, String locateReference) {
    long id = reservations.owned(authentication, locateReference).getLocateId();
    var loan = loans.findById(id).orElseThrow(() -> BorrowerException.missing("Lendora loan not found"));
    return summary(loan, returns.findByLoanIdOrderByReturnIdDesc(id));
  }

  @Transactional
  public Entry submit(Authentication authentication, String locateReference, String requestReference,
                      long quantity) {
    validator.validateIdempotencyKey(requestReference);
    long id = reservations.owned(authentication, locateReference).getLocateId();
    // Serialize capacity checks and idempotency lookups for this loan.
    var loan = loans.findLocked(id).orElseThrow(() -> BorrowerException.missing("Lendora loan not found"));
    var rows = returns.findByLoanIdOrderByReturnIdDesc(id);
    var prior = rows.stream().filter(row -> requestReference.equalsIgnoreCase(row.getRequestReference())).findFirst();
    if (prior.isPresent()) {
      if (prior.get().getQuantity() != quantity) {
        throw BorrowerException.conflict("Return idempotency key was reused with a different quantity");
      }
      return entry(prior.get());
    }
    if (loan.getStatus() != LendoraLoan.Status.SETTLED) {
      throw BorrowerException.conflict("A settled Lendora loan is required");
    }
    var balance = summary(loan, rows);
    if (quantity <= 0 || quantity > balance.outstandingQuantity() - balance.pendingQuantity()) {
      throw BorrowerException.invalid("Return quantity must be within the uncommitted outstanding quantity");
    }

    var now = clock.instant();
    var request = returns.saveAndFlush(new LendoraReturn(id, requestReference, quantity, now));
    var event = EventEnvelope.builder()
        .eventId(UUID.randomUUID().toString()).eventType("LENDORA_RETURN_REQUESTED")
        .schemaVersion(1).producerService("BORROWER").destinationService("CUSTODIAN")
        .correlationId(locateReference).aggregateReference(locateReference).aggregateVersion(0L)
        .occurredAt(now).senderOrganizationReference(mapping.borrowerReference())
        .receiverOrganizationReference(mapping.custodianReference())
        .payload(Map.of("returnId", request.getReturnId(), "loanId", id, "quantity", quantity))
        .build();
    outgoing.enqueue("LENDORA_RETURN", event);
    return entry(request);
  }

  @Transactional
  public void apply(JsonNode confirmation, Status next) {
    long id = confirmation.path("referenceId").asLong();
    var row = returns.findLocked(id)
        .orElseThrow(() -> new IllegalArgumentException("Unknown Lendora return " + id));
    var data = confirmation.path("data");
    String reference = data.path("reference").asText(data.path("reason").asText());
    if (confirmation.path("version").asLong() != 1 || next == Status.PENDING
        || reference.isBlank() || reference.length() > 500) {
      throw new IllegalArgumentException("Invalid Lendora return decision");
    }
    Instant occurredAt = Instant.parse(confirmation.path("occurredAt").asText());
    if (row.getStatus() == next && Objects.equals(row.getDecisionReference(), reference)) return;
    if (row.getStatus() != Status.PENDING) {
      throw new IllegalArgumentException("Conflicting Lendora return decision");
    }
    row.decide(next, occurredAt, reference);
  }

  private Summary summary(LendoraLoan loan, List<LendoraReturn> rows) {
    long settled = 0;
    long pending = 0;
    for (var row : rows) {
      if (row.getStatus() == Status.SETTLED) settled += row.getQuantity();
      if (row.getStatus() == Status.PENDING) pending += row.getQuantity();
    }
    return new Summary(loan.getQuantity() - settled, pending, rows.stream().map(this::entry).toList());
  }

  private Entry entry(LendoraReturn row) {
    return new Entry(row.getReturnId(), row.getQuantity(), row.getStatus(), row.getRequestedAt(),
        row.getDecidedAt(), row.getDecisionReference());
  }
}
