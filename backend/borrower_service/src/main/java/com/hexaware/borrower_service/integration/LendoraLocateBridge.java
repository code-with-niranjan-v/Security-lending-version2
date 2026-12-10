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
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(LendoraLocateMapping.class)
@ConditionalOnProperty(name = "app.lendora-locate.enabled", havingValue = "true")
public class LendoraLocateBridge {
  private final LendoraLocateMapping mapping;
  private final LocateRequestRepository locates;
  private final LendoraReservationService reservations;
  private final EnvelopeCodec codec;
  private final ObjectMapper json;
  private final EventTransport transport;

  @KafkaListener(
      topics = "${app.lendora-locate.requests-topic:sec-lending-requests}",
      groupId = "lendora-locate-requests-v1",
      containerFactory = "messagingListenerFactory")
  public void request(String body, Acknowledgment acknowledgment) {
    EventEnvelope event = codec.decode(body);
    boolean reservation = "LENDORA_RESERVATION_REQUESTED".equals(event.getEventType());
    if ((reservation || "LOCATE_REQUEST_SUBMITTED".equals(event.getEventType()))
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
      var data = reservation
          ? Map.of("locateId", locate.getLocateId(), "quantity", event.getPayload().get("quantity"))
          : Map.of("agreementId", mapping.mslaId(), "securityId", security.lenderId(),
              "quantity", locate.getQuantity(),
              "expiresAt", locate.getRequestTime().plus(Duration.ofHours(24)).toString());
      var command = Map.of(
          "eventId", event.getEventId(),
          "type", reservation ? "RESERVATION_REQUESTED" : "LOCATE_REQUESTED",
          "organizationId", mapping.organizationId(),
          "referenceId", locate.getLocateId(),
          "occurredAt", event.getOccurredAt().toString(),
          "destination", "COUNTERPARTY",
          "mslaId", mapping.mslaId(),
          "lenderExternalId", mapping.lenderExternalId(),
          "data", data);
      transport.send("borrower.commands.v1", Long.toString(mapping.organizationId()), codec.json(command));
    }
    acknowledgment.acknowledge();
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
      case "RESERVATION_CONFIRMED" -> LendoraReservation.Status.ACTIVE;
      case "RESERVATION_REJECTED" -> LendoraReservation.Status.REJECTED;
      case "RESERVATION_EXPIRED" -> LendoraReservation.Status.EXPIRED;
      case "RESERVATION_RELEASED" -> LendoraReservation.Status.RELEASED;
      default -> null;
    };
    if ((approved || "LOCATE_REJECTED".equals(type) || reservationStatus != null)
        && message.path("organizationId").asLong() == mapping.organizationId()) {
      if (counterparty == null || !mapping.lenderExternalId().equals(
          new String(counterparty, java.nio.charset.StandardCharsets.UTF_8))) {
        throw new IllegalArgumentException("Confirmation has an unexpected FIX counterparty");
      }
      if (reservationStatus != null) {
        reservations.apply(message, reservationStatus);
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
