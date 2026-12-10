package com.hexaware.borrower_service;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.hexaware.borrower_service.entity.LocateRequest;
import com.hexaware.borrower_service.enums.LocateStatus;
import com.hexaware.borrower_service.integration.LendoraLocateBridge;
import com.hexaware.borrower_service.integration.LendoraLocateMapping;
import com.hexaware.borrower_service.integration.LendoraLoanService;
import com.hexaware.borrower_service.integration.LendoraReservation;
import com.hexaware.borrower_service.integration.LendoraReservationService;
import com.hexaware.borrower_service.kafka.config.MessagingProperties;
import com.hexaware.borrower_service.kafka.event.EnvelopeCodec;
import com.hexaware.borrower_service.kafka.event.EventEnvelope;
import com.hexaware.borrower_service.kafka.producer.EventTransport;
import com.hexaware.borrower_service.kafka.inbox.LocateRequestDecisionHandler;
import com.hexaware.borrower_service.repository.LocateRequestRepository;
import jakarta.validation.Validation;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.support.Acknowledgment;
import tools.jackson.databind.json.JsonMapper;

class LendoraLocateBridgeTest {
  private static final String ISIN = "INE002A01018";
  private static final String EVENT = "e0184826-a66c-4c89-96f6-fd6853769a27";
  private static final Instant REQUEST_TIME = Instant.parse("2026-12-09T10:00:00Z");
  private final JsonMapper json = JsonMapper.builder().findAndAddModules().build();
  private final LocateRequestRepository locates = mock(LocateRequestRepository.class);
  private final EventTransport transport = mock(EventTransport.class);
  private final Acknowledgment ack = mock(Acknowledgment.class);
  private final LendoraLocateMapping mapping = new LendoraLocateMapping(
      "BORROWER-1", "CUSTODIAN-1", "MSLA-1", 101, 201, "LENDER-1",
      LocalDate.parse("2026-01-01"), LocalDate.parse("2027-01-01"), "INR",
      Map.of(ISIN, new LendoraLocateMapping.Security(301, "RELIANCE", "Reliance", "EQUITY")),
      "sec-lending-responses");

  @Test
  void mapsRequestToStableLendoraCommand() {
    try (var validation = Validation.buildDefaultValidatorFactory()) {
      var codec = new EnvelopeCodec(json, validation.getValidator(), new MessagingProperties());
      var bridge = new LendoraLocateBridge(mapping, locates, mock(LendoraReservationService.class), mock(LendoraLoanService.class), codec, json, transport);
      when(locates.findByLocateReferenceAndBorrowerOrganizationReference("LOC-1", "BORROWER-1"))
          .thenReturn(Optional.of(locate()));
      var event = EventEnvelope.builder().eventId(EVENT).eventType("LOCATE_REQUEST_SUBMITTED")
          .schemaVersion(1).producerService("BORROWER").destinationService("CUSTODIAN")
          .senderOrganizationReference("BORROWER-1").receiverOrganizationReference("CUSTODIAN-1")
          .aggregateReference("LOC-1").correlationId("LOC-1").aggregateVersion(0L)
          .occurredAt(REQUEST_TIME).payload(Map.of()).build();

      bridge.request(codec.encode(event), ack);
      bridge.request(codec.encode(event), ack);

      var payload = ArgumentCaptor.forClass(String.class);
      verify(transport, times(2)).send(eq("borrower.commands.v1"), eq("101"), payload.capture());
      assertEquals(payload.getAllValues().get(0), payload.getValue());
      var command = json.readTree(payload.getValue());
      assertEquals(EVENT, command.path("eventId").asText());
      assertEquals(13, command.path("referenceId").asLong());
      assertEquals(201, command.path("mslaId").asLong());
      assertEquals(301, command.path("data").path("securityId").asLong());
      verify(ack, times(2)).acknowledge();
    }
  }

  @Test
  void mapsPartialApprovalAndChecksFixCounterparty() {
    try (var validation = Validation.buildDefaultValidatorFactory()) {
      var codec = new EnvelopeCodec(json, validation.getValidator(), new MessagingProperties());
      var bridge = new LendoraLocateBridge(mapping, locates, mock(LendoraReservationService.class), mock(LendoraLoanService.class), codec, json, transport);
      when(locates.findById(13L)).thenReturn(Optional.of(locate()));
      String body = codec.json(Map.of(
          "eventId", EVENT, "type", "LOCATE_APPROVED", "organizationId", 101,
          "referenceId", 13, "version", 1, "occurredAt", "2026-12-09T11:00:00Z",
          "data", Map.of("approvedQuantity", 7)));
      assertThrows(IllegalArgumentException.class, () -> bridge.confirmation(body, null, ack));
      verifyNoInteractions(transport, ack);

      bridge.confirmation(body, "LENDER-1".getBytes(StandardCharsets.UTF_8), ack);

      var payload = ArgumentCaptor.forClass(String.class);
      verify(transport).send(eq("sec-lending-responses"), eq("LOC-1"), payload.capture());
      var event = codec.decode(payload.getValue());
      assertEquals("LOCATE_REQUEST_DECISION", event.getEventType());
      assertEquals(EVENT, event.getEventId());
      assertEquals("APPROVED", event.getPayload().get("decisionStatus"));
      assertEquals(7, ((Number) event.getPayload().get("approvedQuantity")).intValue());
      assertEquals(10, ((Number) event.getPayload().get("quantity")).intValue());
      var pending = locate();
      when(locates.findLockedByLocateReference("LOC-1")).thenReturn(Optional.of(pending));
      var clock = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC);
      new LocateRequestDecisionHandler(locates, clock).handle(event);
      assertEquals(LocateStatus.APPROVED, pending.getStatus());
      assertEquals(7L, pending.getApprovedQuantity());
      verify(ack).acknowledge();
    }
  }

  @Test
  void forwardsRejectionWithoutAnApprovedQuantity() {
    try (var validation = Validation.buildDefaultValidatorFactory()) {
      var codec = new EnvelopeCodec(json, validation.getValidator(), new MessagingProperties());
      var bridge = new LendoraLocateBridge(mapping, locates, mock(LendoraReservationService.class), mock(LendoraLoanService.class), codec, json, transport);
      when(locates.findById(13L)).thenReturn(Optional.of(locate()));
      var body = codec.json(Map.of(
          "eventId", EVENT, "type", "LOCATE_REJECTED", "organizationId", 101,
          "referenceId", 13, "version", 1, "occurredAt", "2026-12-09T11:00:00Z",
          "data", Map.of("reason", "Inventory unavailable")));

      bridge.confirmation(body, "LENDER-1".getBytes(StandardCharsets.UTF_8), ack);

      var payload = ArgumentCaptor.forClass(String.class);
      verify(transport).send(eq("sec-lending-responses"), eq("LOC-1"), payload.capture());
      var details = codec.decode(payload.getValue()).getPayload();
      assertEquals("REJECTED", details.get("decisionStatus"));
      assertEquals("Inventory unavailable", details.get("responseReason"));
      assertFalse(details.containsKey("approvedQuantity"));
      verify(ack).acknowledge();
    }
  }

  @Test
  void conveysReservationCommandsAndDecisionsOverTheExistingFixTopics() {
    try (var validation = Validation.buildDefaultValidatorFactory()) {
      var codec = new EnvelopeCodec(json, validation.getValidator(), new MessagingProperties());
      var reservations = mock(LendoraReservationService.class);
      var bridge = new LendoraLocateBridge(mapping, locates, reservations, mock(LendoraLoanService.class), codec, json, transport);
      when(locates.findByLocateReferenceAndBorrowerOrganizationReference("LOC-1", "BORROWER-1"))
          .thenReturn(Optional.of(locate()));
      var request = EventEnvelope.builder().eventId(EVENT).eventType("LENDORA_RESERVATION_REQUESTED")
          .schemaVersion(1).producerService("BORROWER").destinationService("CUSTODIAN")
          .senderOrganizationReference("BORROWER-1").receiverOrganizationReference("CUSTODIAN-1")
          .aggregateReference("LOC-1").correlationId("LOC-1").aggregateVersion(0L)
          .occurredAt(REQUEST_TIME).payload(Map.of("locateId", 13, "quantity", 7)).build();
      bridge.request(codec.encode(request), ack);

      var payload = ArgumentCaptor.forClass(String.class);
      verify(transport).send(eq("borrower.commands.v1"), eq("101"), payload.capture());
      var command = json.readTree(payload.getValue());
      assertEquals("RESERVATION_REQUESTED", command.path("type").asText());
      assertEquals(13L, command.path("referenceId").asLong());
      assertEquals(13L, command.path("data").path("locateId").asLong());
      assertEquals(7L, command.path("data").path("quantity").asLong());

      String body = codec.json(Map.of(
          "type", "RESERVATION_CONFIRMED", "organizationId", 101, "referenceId", 13,
          "version", 1, "data", Map.of("quantity", 7)));
      bridge.confirmation(body, "LENDER-1".getBytes(StandardCharsets.UTF_8), ack);
      verify(reservations).apply(json.readTree(body), LendoraReservation.Status.ACTIVE);
      verify(ack, times(2)).acknowledge();
    }
  }

  @Test
  void stagesCashPledgeBeforeLoanWithReplaySafeIdentifiers() {
    try (var validation = Validation.buildDefaultValidatorFactory()) {
      var codec = new EnvelopeCodec(json, validation.getValidator(), new MessagingProperties());
      var bridge = new LendoraLocateBridge(mapping, locates, mock(LendoraReservationService.class),
          mock(LendoraLoanService.class), codec, json, transport);
      when(locates.findByLocateReferenceAndBorrowerOrganizationReference("LOC-1", "BORROWER-1"))
          .thenReturn(Optional.of(locate()));
      var event = EventEnvelope.builder().eventId(EVENT).eventType("LENDORA_LOAN_REQUESTED")
          .schemaVersion(1).producerService("BORROWER").destinationService("CUSTODIAN")
          .senderOrganizationReference("BORROWER-1").receiverOrganizationReference("CUSTODIAN-1")
          .aggregateReference("LOC-1").correlationId("LOC-1").aggregateVersion(0L)
          .occurredAt(REQUEST_TIME)
          .payload(Map.of("reservationId", 13, "quantity", 7, "cashCollateral", new BigDecimal("500.25")))
          .build();

      bridge.request(codec.encode(event), ack);
      bridge.request(codec.encode(event), ack);

      var body = ArgumentCaptor.forClass(String.class);
      var order = inOrder(transport, ack);
      for (int attempt = 0; attempt < 2; attempt++) {
        order.verify(transport, times(2)).send(eq("borrower.commands.v1"), eq("101"), body.capture());
        order.verify(ack).acknowledge();
      }
      var commands = body.getAllValues();
      assertEquals(commands.subList(0, 2), commands.subList(2, 4));
      var pledge = json.readTree(commands.get(0));
      var loan = json.readTree(commands.get(1));
      assertEquals("COLLATERAL_PLEDGE_REQUESTED", pledge.path("type").asText());
      assertEquals(EVENT + ":pledge", pledge.path("eventId").asText());
      assertEquals("LOAN_REQUESTED", loan.path("type").asText());
      assertEquals(EVENT, loan.path("eventId").asText());
      assertEquals(13, loan.path("data").path("reservationId").asLong());
      assertEquals(pledge.path("data").path("allocation"), loan.path("data").path("collateral").get(0));
    }
  }

  private LocateRequest locate() {
    return LocateRequest.builder().locateId(13L).locateReference("LOC-1")
        .borrowerOrganizationReference("BORROWER-1").custodianOrganizationReference("CUSTODIAN-1")
        .mslaReference("MSLA-1").securityIsin(ISIN).quantity(10L).requestTime(REQUEST_TIME)
        .status(LocateStatus.PENDING).decisionSourceVersion(0L).build();
  }
}
