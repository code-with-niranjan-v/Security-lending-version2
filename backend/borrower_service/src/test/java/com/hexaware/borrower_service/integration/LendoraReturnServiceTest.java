package com.hexaware.borrower_service.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.hexaware.borrower_service.entity.LocateRequest;
import com.hexaware.borrower_service.exception.BorrowerException;
import com.hexaware.borrower_service.integration.LendoraReturn.Status;
import com.hexaware.borrower_service.kafka.event.EventEnvelope;
import com.hexaware.borrower_service.service.loan.LoanRequestSubmissionValidator;
import com.hexaware.borrower_service.service.messaging.OutgoingEventService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.core.Authentication;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

class LendoraReturnServiceTest {
  private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");
  private final LendoraReservationService reservations = mock(LendoraReservationService.class);
  private final LendoraLoanRepository loans = mock(LendoraLoanRepository.class);
  private final LendoraReturnRepository returns = mock(LendoraReturnRepository.class);
  private final OutgoingEventService outgoing = mock(OutgoingEventService.class);
  private final Authentication user = mock(Authentication.class);
  private final JsonMapper json = JsonMapper.builder().build();
  private final LendoraLocateMapping mapping = new LendoraLocateMapping(
      "BORROWER", "LENDORA", "MSLA", 101, 201, "LENDER-1", null, null, "INR",
      Map.of(), "sec-lending-responses");
  private final LendoraReturnService service = new LendoraReturnService(
      reservations, loans, returns, mock(LoanRequestSubmissionValidator.class),
      mapping, outgoing, Clock.fixed(NOW, ZoneOffset.UTC));
  private final LendoraLoan loan = new LendoraLoan(13, 10, new BigDecimal("1200.25"), null);

  @BeforeEach
  void owner() {
    when(reservations.owned(user, "LOC-1")).thenReturn(LocateRequest.builder().locateId(13L).build());
    loan.decide(LendoraLoan.Status.SETTLED, 2, null);
    when(loans.findLocked(13L)).thenReturn(Optional.of(loan));
    when(loans.findById(13L)).thenReturn(Optional.of(loan));
  }

  @Test
  void queuesOneReturnAndBlocksQuantityAlreadyPending() {
    when(returns.saveAndFlush(any())).thenAnswer(invocation -> {
      LendoraReturn row = invocation.getArgument(0);
      ReflectionTestUtils.setField(row, "returnId", 21L);
      when(returns.findByLoanIdOrderByReturnIdDesc(13L)).thenReturn(List.of(row));
      return row;
    });
    var first = service.submit(user, "LOC-1", "RET-1", 7);
    assertEquals(Status.PENDING, first.status());
    assertEquals(first, service.submit(user, "LOC-1", "RET-1", 7));
    assertThrows(BorrowerException.class, () -> service.submit(user, "LOC-1", "RET-1", 6));
    assertThrows(BorrowerException.class, () -> service.submit(user, "LOC-1", "RET-2", 4));
    var event = ArgumentCaptor.forClass(EventEnvelope.class);
    verify(outgoing).enqueue(eq("LENDORA_RETURN"), event.capture());
    assertEquals(21L, event.getValue().getPayload().get("returnId"));
    assertEquals(13L, event.getValue().getPayload().get("loanId"));
  }

  @Test
  void partialAndFullSettlementReduceOnlyTheSettledBalance() {
    var partial = row(21L, "RET-1", 4);
    var rejected = row(22L, "RET-2", 6);
    var full = row(23L, "RET-3", 6);
    when(returns.findByLoanIdOrderByReturnIdDesc(13L)).thenReturn(List.of(partial, rejected));
    service.apply(decision(21, "CUSTODY-1", "reference"), Status.SETTLED);
    service.apply(decision(21, "CUSTODY-1", "reference"), Status.SETTLED);
    assertEquals(6, service.get(user, "LOC-1").outstandingQuantity());
    assertEquals(6, service.get(user, "LOC-1").pendingQuantity());

    service.apply(decision(22, "Delivery did not arrive", "reason"), Status.REJECTED);
    assertEquals(0, service.get(user, "LOC-1").pendingQuantity());
    assertEquals(6, service.get(user, "LOC-1").outstandingQuantity());
    when(returns.findByLoanIdOrderByReturnIdDesc(13L)).thenReturn(List.of(partial, rejected, full));
    service.apply(decision(23, "CUSTODY-2", "reference"), Status.SETTLED);
    assertEquals(0, service.get(user, "LOC-1").outstandingQuantity());
    assertThrows(IllegalArgumentException.class,
        () -> service.apply(decision(23, "Conflict", "reason"), Status.REJECTED));
  }

  private LendoraReturn row(long id, String key, long quantity) {
    var row = new LendoraReturn(13, key, quantity, NOW);
    ReflectionTestUtils.setField(row, "returnId", id);
    when(returns.findLocked(id)).thenReturn(Optional.of(row));
    return row;
  }

  private tools.jackson.databind.JsonNode decision(long id, String value, String field) {
    return json.valueToTree(Map.of("referenceId", id, "version", 1, "occurredAt", NOW.toString(),
        "data", Map.of(field, value)));
  }
}
