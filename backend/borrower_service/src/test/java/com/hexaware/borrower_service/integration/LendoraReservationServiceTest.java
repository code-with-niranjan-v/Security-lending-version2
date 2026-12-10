package com.hexaware.borrower_service.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.hexaware.borrower_service.entity.LocateRequest;
import com.hexaware.borrower_service.enums.LocateStatus;
import com.hexaware.borrower_service.exception.BorrowerException;
import com.hexaware.borrower_service.integration.LendoraReservation.Status;
import com.hexaware.borrower_service.kafka.event.EventEnvelope;
import com.hexaware.borrower_service.repository.LocateRequestRepository;
import com.hexaware.borrower_service.security.authentication.LocalUserAuthentication;
import com.hexaware.borrower_service.service.loan.LoanRequestSubmissionValidator;
import com.hexaware.borrower_service.service.messaging.OutgoingEventService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class LendoraReservationServiceTest {
  private static final String ISIN = "INE002A01018";
  private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");
  private final LocateRequestRepository locates = mock(LocateRequestRepository.class);
  private final LendoraReservationRepository reservations = mock(LendoraReservationRepository.class);
  private final LoanRequestSubmissionValidator validator = mock(LoanRequestSubmissionValidator.class);
  private final OutgoingEventService outgoing = mock(OutgoingEventService.class);
  private final LocalUserAuthentication user = mock(LocalUserAuthentication.class);
  private final JsonMapper json = JsonMapper.builder().build();
  private final LendoraLocateMapping mapping = new LendoraLocateMapping(
      "BORROWER", "LENDORA", "MSLA", 101, 201, "LENDER-1",
      LocalDate.parse("2026-01-01"), LocalDate.parse("2027-01-01"), "INR",
      Map.of(ISIN, new LendoraLocateMapping.Security(301, "RELIANCE", "Reliance", "EQUITY")),
      "sec-lending-responses");
  private final LendoraReservationService service = new LendoraReservationService(
      locates, reservations, validator, mapping, outgoing, Clock.fixed(NOW, ZoneOffset.UTC));
  private final LocateRequest locate = LocateRequest.builder()
      .locateId(13L).locateReference("LOC-1").borrowerOrganizationReference("BORROWER")
      .custodianOrganizationReference("LENDORA").mslaReference("MSLA").securityIsin(ISIN)
      .status(LocateStatus.APPROVED).approvedQuantity(10L).expiryTime(NOW.plusSeconds(3600)).build();

  @BeforeEach
  void owner() {
    when(validator.requireBorrower(user)).thenReturn(user);
    when(user.getOrganizationReference()).thenReturn("BORROWER");
    when(locates.findByLocateReferenceAndBorrowerOrganizationReference("LOC-1", "BORROWER"))
        .thenReturn(Optional.of(locate));
    when(locates.findLockedByLocateId(13L)).thenReturn(Optional.of(locate));
  }

  @Test
  void queuesOneReservationAndReusesItOnRetry() {
    when(reservations.save(any())).thenAnswer(invocation -> {
      LendoraReservation row = invocation.getArgument(0);
      when(reservations.findById(13L)).thenReturn(Optional.of(row));
      return row;
    });
    var result = service.submit(user, "LOC-1", 8);
    assertEquals(Status.REQUESTED, result.status());
    assertEquals(result, service.submit(user, "LOC-1", 8));
    assertThrows(BorrowerException.class, () -> service.submit(user, "LOC-1", 9));
    var event = ArgumentCaptor.forClass(EventEnvelope.class);
    verify(outgoing).enqueue(eq("LENDORA_RESERVATION"), event.capture());
    assertEquals(13L, event.getValue().getPayload().get("locateId"));
    assertEquals(8L, event.getValue().getPayload().get("quantity"));
  }

  @Test
  void rejectsExpiredAndExcessQuantity() {
    assertThrows(BorrowerException.class, () -> service.submit(user, "LOC-1", 11));
    locate.setExpiryTime(NOW);
    assertThrows(BorrowerException.class, () -> service.submit(user, "LOC-1", 1));
    verifyNoInteractions(outgoing);
  }

  @Test
  void appliesPartialApprovalAndExpiryIdempotently() {
    var row = new LendoraReservation(13L, 8, NOW.plusSeconds(3600));
    when(reservations.findLocked(13L)).thenReturn(Optional.of(row));
    var approved = json.valueToTree(Map.of("referenceId", 13L, "version", 1, "data", Map.of("quantity", 6L)));
    var expired = json.valueToTree(Map.of("referenceId", 13L, "version", 2));
    service.apply(approved, Status.ACTIVE);
    service.apply(approved, Status.ACTIVE);
    assertEquals(6L, row.getApprovedQuantity());
    service.apply(expired, Status.EXPIRED);
    service.apply(approved, Status.ACTIVE);
    assertEquals(Status.EXPIRED, row.getStatus());
    assertEquals(2L, row.getDecisionVersion());
  }
}
