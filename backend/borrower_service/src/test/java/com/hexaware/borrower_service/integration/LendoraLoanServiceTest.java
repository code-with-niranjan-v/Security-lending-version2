package com.hexaware.borrower_service.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.hexaware.borrower_service.entity.LocateRequest;
import com.hexaware.borrower_service.exception.BorrowerException;
import com.hexaware.borrower_service.integration.LendoraLoan.CollateralStatus;
import com.hexaware.borrower_service.integration.LendoraLoan.Status;
import com.hexaware.borrower_service.kafka.event.EventEnvelope;
import com.hexaware.borrower_service.service.messaging.OutgoingEventService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.core.Authentication;
import tools.jackson.databind.json.JsonMapper;

class LendoraLoanServiceTest {
  private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");
  private final LendoraReservationService reservations = mock(LendoraReservationService.class);
  private final LendoraReservationRepository reservationRows = mock(LendoraReservationRepository.class);
  private final LendoraLoanRepository loans = mock(LendoraLoanRepository.class);
  private final OutgoingEventService outgoing = mock(OutgoingEventService.class);
  private final Authentication user = mock(Authentication.class);
  private final JsonMapper json = JsonMapper.builder().build();
  private final LendoraLocateMapping mapping = new LendoraLocateMapping(
      "BORROWER", "LENDORA", "MSLA", 101, 201, "LENDER-1", null, null, "INR",
      Map.of(), "sec-lending-responses");
  private final LendoraLoanService service = new LendoraLoanService(
      reservations, reservationRows, loans, mapping, outgoing, Clock.fixed(NOW, ZoneOffset.UTC));
  private final BigDecimal cash = new BigDecimal("1200.25");

  @BeforeEach
  void owner() {
    when(reservations.owned(user, "LOC-1"))
        .thenReturn(LocateRequest.builder().locateId(13L).build());
    var reservation = new LendoraReservation(13, 10, NOW.plusSeconds(3600));
    reservation.decide(LendoraReservation.Status.ACTIVE, 1, 8L, null);
    when(reservationRows.findLocked(13L)).thenReturn(Optional.of(reservation));
  }

  @Test
  void queuesLoanOnceForAnActiveReservation() {
    when(loans.save(any())).thenAnswer(invocation -> {
      LendoraLoan row = invocation.getArgument(0);
      when(loans.findById(13L)).thenReturn(Optional.of(row));
      return row;
    });
    var maturity = NOW.plusSeconds(7200);
    var result = service.submit(user, "LOC-1", 7, cash, maturity);
    assertEquals(Status.SUBMITTED, result.status());
    assertEquals(CollateralStatus.PLEDGE_PENDING, result.collateralStatus());
    assertEquals(result, service.submit(user, "LOC-1", 7, new BigDecimal("1200.250"), maturity));
    assertThrows(BorrowerException.class, () -> service.submit(user, "LOC-1", 8, cash, maturity));
    var event = ArgumentCaptor.forClass(EventEnvelope.class);
    verify(outgoing).enqueue(eq("LENDORA_LOAN"), event.capture());
    assertEquals(13L, event.getValue().getPayload().get("reservationId"));
    assertEquals(cash, event.getValue().getPayload().get("cashCollateral"));
  }

  @Test
  void blocksExcessQuantityAndExpiredReservations() {
    assertThrows(BorrowerException.class, () -> service.submit(user, "LOC-1", 9, cash, null));
    var expired = new LendoraReservation(13, 10, NOW);
    expired.decide(LendoraReservation.Status.ACTIVE, 1, 8L, null);
    when(reservationRows.findLocked(13L)).thenReturn(Optional.of(expired));
    assertThrows(BorrowerException.class, () -> service.submit(user, "LOC-1", 7, cash, null));
    verifyNoInteractions(outgoing);
  }

  @Test
  void tracksApprovalCollateralAndSettlementAsSeparateConfirmations() {
    var loan = new LendoraLoan(13, 7, cash, null);
    when(loans.findLocked(13L)).thenReturn(Optional.of(loan));
    var first = json.valueToTree(Map.of("referenceId", 13, "version", 1));
    var settled = json.valueToTree(Map.of("referenceId", 13, "version", 2));
    service.applyLoan(first, Status.APPROVED_PENDING_SETTLEMENT);
    assertEquals(Status.APPROVED_PENDING_SETTLEMENT, loan.getStatus());
    assertEquals(CollateralStatus.PLEDGE_PENDING, loan.getCollateralStatus());
    service.applyCollateral(first, CollateralStatus.POSTED);
    service.applyLoan(settled, Status.SETTLED);
    service.applyLoan(first, Status.APPROVED_PENDING_SETTLEMENT);
    service.applyLoan(settled, Status.SETTLED);
    assertEquals(Status.SETTLED, loan.getStatus());
    assertEquals(CollateralStatus.POSTED, loan.getCollateralStatus());
    assertEquals(2, loan.getDecisionVersion());
  }
  @Test
  void recordsCashReleaseWithoutDoubleCountingReplay() {
    var loan = new LendoraLoan(13, 7, cash, null);
    when(loans.findLocked(13L)).thenReturn(Optional.of(loan));
    service.applyCollateral(json.valueToTree(Map.of("referenceId", 13, "version", 1)),
        CollateralStatus.POSTED);
    var release = json.valueToTree(Map.of(
        "referenceId", 13, "version", 2, "data", Map.of("cashAmount", cash)));
    service.applyCollateralRelease(release);
    service.applyCollateralRelease(release);
    assertEquals(CollateralStatus.RELEASED, loan.getCollateralStatus());
    assertEquals(cash, loan.getReleasedCash());
  }
}
