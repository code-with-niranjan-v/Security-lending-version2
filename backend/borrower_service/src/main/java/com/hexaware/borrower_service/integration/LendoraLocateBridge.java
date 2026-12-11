package com.hexaware.borrower_service.integration;

import com.hexaware.borrower_service.kafka.event.EnvelopeCodec;
import com.hexaware.borrower_service.kafka.event.EventEnvelope;
import com.hexaware.borrower_service.kafka.producer.EventTransport;
import com.hexaware.borrower_service.repository.LocateRequestRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lendora-locate.enabled", havingValue = "true")
public class LendoraLocateBridge {
  private final LendoraLocateMapping mapping;
  private final LocateRequestRepository locates;
  private final LendoraReservationService reservations;
  private final LendoraLoanService loans;
  private final LendoraReturnService returns;
  private final EnvelopeCodec codec;
  private final ObjectMapper json;
  private final EventTransport transport;

  @KafkaListener(
      topics = "${app.lendora-locate.requests-topic:sec-lending-requests}",
      groupId = "lendora-locate-requests-v1",
      containerFactory = "messagingListenerFactory")
  public void request(String body, Acknowledgment acknowledgment) {
    EventEnvelope event = codec.decode(body);
    if ("LENDORA_AGREEMENT_ACCEPTED".equals(event.getEventType())
        && "BORROWER".equals(event.getProducerService())
        && "CUSTODIAN".equals(event.getDestinationService())
        && mapping.borrowerReference().equals(event.getSenderOrganizationReference())
        && mapping.custodianReference().equals(event.getReceiverOrganizationReference())) {
      long agreementId = ((Number) event.getPayload().get("lenderAgreementId")).longValue();
      if (agreementId != mapping.mslaId()) {
        throw new IllegalArgumentException("Agreement acceptance does not match the lender mapping");
      }
      publish(event, event.getEventId(), "AGREEMENT_ACCEPTED", mapping.mslaId(), event.getPayload());
      acknowledgment.acknowledge();
      return;
    }
    boolean reservation = "LENDORA_RESERVATION_REQUESTED".equals(event.getEventType());
    boolean loan = "LENDORA_LOAN_REQUESTED".equals(event.getEventType());
    boolean securitiesReturn = "LENDORA_RETURN_REQUESTED".equals(event.getEventType());
    if ((reservation || loan || securitiesReturn || "LOCATE_REQUEST_SUBMITTED".equals(event.getEventType()))
        && "BORROWER".equals(event.getProducerService())
        && "CUSTODIAN".equals(event.getDestinationService())
        && mapping.borrowerReference().equals(event.getSenderOrganizationReference())
        && mapping.custodianReference().equals(event.getReceiverOrganizationReference())) {
      var locate = locates.findByLocateReferenceAndBorrowerOrganizationReference(
          event.getAggregateReference(), mapping.borrowerReference()).orElseThrow();
      var security = mapping.securities().get(locate.getSecurityIsin());
      if (!mapping.custodianReference().equals(locate.getCustodianOrganizationReference())
          || !mapping.mslaReference().equals(locate.getMslaReference())
          || security == null) {
        throw new IllegalArgumentException("No Lendora mapping for locate " + locate.getLocateReference());
      }
      long referenceId = locate.getLocateId();
      if (securitiesReturn) {
        var returnId = ((Number) event.getPayload().get("returnId")).longValue();
        publish(event, event.getEventId(), "RETURN_REQUESTED", returnId,
            Map.of("loanId", referenceId, "quantity", event.getPayload().get("quantity"),
                "recallId", 0, "marginCallId", 0));
      } else if (loan) {
        var allocation = Map.of(
            "assetType", "CASH", "quantity", 0, "cashAmount", event.getPayload().get("cashCollateral"));
        // Stage the pledge first. Both commands share the borrower Kafka key.
        publish(event, event.getEventId() + ":pledge", "COLLATERAL_PLEDGE_REQUESTED", referenceId,
            Map.of("positionId", referenceId, "allocation", allocation));
        var data = new LinkedHashMap<String, Object>();
        data.put("reservationId", referenceId);
        data.put("quantity", event.getPayload().get("quantity"));
        data.put("collateral", java.util.List.of(allocation));
        if (event.getPayload().containsKey("maturityAt")) {
          data.put("maturityAt", event.getPayload().get("maturityAt"));
        }
        publish(event, event.getEventId(), "LOAN_REQUESTED", referenceId, data);
      } else if (reservation) {
        publish(event, event.getEventId(), "RESERVATION_REQUESTED", referenceId,
            Map.of("locateId", referenceId, "quantity", event.getPayload().get("quantity")));
      } else {
        publish(event, event.getEventId(), "LOCATE_REQUESTED", referenceId,
            Map.of("agreementId", mapping.mslaId(), "securityId", security.lenderId(),
                "quantity", locate.getQuantity(),
                "expiresAt", locate.getRequestTime().plus(Duration.ofHours(24)).toString()));
      }
    }
    acknowledgment.acknowledge();
  }

  private void publish(EventEnvelope event, String eventId, String type, long referenceId,
                       Map<String, ?> data) {
    var command = Map.of(
        "eventId", eventId,
        "type", type,
        "organizationId", mapping.organizationId(),
        "referenceId", referenceId,
        "occurredAt", event.getOccurredAt().toString(),
        "destination", "COUNTERPARTY",
        "mslaId", mapping.mslaId(),
        "lenderExternalId", mapping.lenderExternalId(),
        "data", data);
    transport.send("borrower.commands.v1", Long.toString(mapping.organizationId()), codec.json(command));
  }

  @KafkaListener(
      topics = "borrower.confirmations.v1",
      groupId = "lendora-locate-confirmations-v1",
      containerFactory = "messagingListenerFactory")
  public void confirmation(
      String body,
      @Header(name = "x-counterparty-id", required = false) byte[] counterparty,
      Acknowledgment acknowledgment) {
    JsonNode message = json.readTree(body);
    String type = message.path("type").asText();
    boolean approved = "LOCATE_APPROVED".equals(type);
    var reservationStatus = switch (type) {
      case "RESERVATION_CONFIRMED", "RESERVATION_UPDATED" -> LendoraReservation.Status.ACTIVE;
      case "RESERVATION_REJECTED" -> LendoraReservation.Status.REJECTED;
      case "RESERVATION_EXPIRED" -> LendoraReservation.Status.EXPIRED;
      case "RESERVATION_RELEASED" -> LendoraReservation.Status.RELEASED;
      default -> null;
    };
    var loanStatus = switch (type) {
      case "LOAN_APPROVED" -> LendoraLoan.Status.APPROVED_PENDING_SETTLEMENT;
      case "LOAN_SETTLED" -> LendoraLoan.Status.SETTLED;
      case "LOAN_REJECTED" -> LendoraLoan.Status.REJECTED;
      default -> null;
    };
    var collateralStatus = switch (type) {
      case "COLLATERAL_PLEDGED" -> LendoraLoan.CollateralStatus.POSTED;
      case "COLLATERAL_REJECTED" -> LendoraLoan.CollateralStatus.REJECTED;
      default -> null;
    };
    var returnStatus = switch (type) {
      case "RETURN_SETTLED" -> LendoraReturn.Status.SETTLED;
      case "RETURN_REJECTED" -> LendoraReturn.Status.REJECTED;
      default -> null;
    };
    boolean collateralRelease = "COLLATERAL_RELEASED".equals(type);
    if ((approved || "LOCATE_REJECTED".equals(type) || reservationStatus != null
        || loanStatus != null || collateralStatus != null || returnStatus != null || collateralRelease)
        && message.path("organizationId").asLong() == mapping.organizationId()) {
      if (counterparty == null || !mapping.lenderExternalId().equals(
          new String(counterparty, java.nio.charset.StandardCharsets.UTF_8))) {
        throw new IllegalArgumentException("Confirmation has an unexpected FIX counterparty");
      }
      if (reservationStatus != null || loanStatus != null || collateralStatus != null
          || returnStatus != null || collateralRelease) {
        if (reservationStatus != null) reservations.apply(message, reservationStatus);
        else if (loanStatus != null) loans.applyLoan(message, loanStatus);
        else if (collateralStatus != null) loans.applyCollateral(message, collateralStatus);
        else if (returnStatus != null) returns.apply(message, returnStatus);
        else loans.applyCollateralRelease(message);
        acknowledgment.acknowledge();
        return;
      }
      var locate = locates.findById(message.path("referenceId").asLong()).orElseThrow();
      if (!Objects.equals(locate.getBorrowerOrganizationReference(), mapping.borrowerReference())
          || !Objects.equals(locate.getCustodianOrganizationReference(), mapping.custodianReference())
          || !Objects.equals(locate.getMslaReference(), mapping.mslaReference())
          || message.path("version").asLong() != 1) {
        throw new IllegalArgumentException("Lendora locate decision does not match the configured borrower or decision version");
      }
      String reference = locate.getLocateReference();
      Instant occurredAt = Instant.parse(message.path("occurredAt").asText());
      var details = new LinkedHashMap<String, Object>();
      details.put("payloadVersion", 1);
      details.put("locateReference", reference);
      details.put("borrowerOrganizationReference", mapping.borrowerReference());
      details.put("custodianOrganizationReference", mapping.custodianReference());
      details.put("decisionVersion", 1);
      details.put("respondedAt", occurredAt.toString());
      details.put("mslaReference", locate.getMslaReference());
      details.put("securityIsin", locate.getSecurityIsin());
      details.put("quantity", locate.getQuantity());
      details.put("decisionStatus", approved ? "APPROVED" : "REJECTED");
      if (approved) {
        details.put("approvedQuantity", message.path("data").path("approvedQuantity").asLong());
        details.put("expiryTime", locate.getRequestTime().plus(Duration.ofHours(24)).toString());
      } else {
        details.put("responseReason", message.path("data").path("reason").asText());
      }
      var event = EventEnvelope.builder()
          .eventId(UUID.fromString(message.path("eventId").asText()).toString())
          .eventType("LOCATE_REQUEST_DECISION")
          .schemaVersion(1)
          .producerService("CUSTODIAN")
          .destinationService("BORROWER")
          .correlationId(reference)
          .aggregateReference(reference)
          .aggregateVersion(1L)
          .occurredAt(occurredAt)
          .senderOrganizationReference(mapping.custodianReference())
          .receiverOrganizationReference(mapping.borrowerReference())
          .payload(details)
          .build();
      transport.send(mapping.responsesTopic(), reference, codec.encode(event));
    }
    acknowledgment.acknowledge();
  }
}
