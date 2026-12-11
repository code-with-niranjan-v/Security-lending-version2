package com.hexaware.borrower_service.integration;

import com.hexaware.borrower_service.enums.UserStatus;
import com.hexaware.borrower_service.exception.BorrowerException;
import com.hexaware.borrower_service.kafka.event.EventEnvelope;
import com.hexaware.borrower_service.repository.OutboxEventRepository;
import com.hexaware.borrower_service.repository.UserRepository;
import com.hexaware.borrower_service.service.loan.LoanRequestSubmissionValidator;
import com.hexaware.borrower_service.service.messaging.OutgoingEventService;
import java.time.Clock;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/lendora/agreement-offer")
@ConditionalOnProperty(name = "app.lendora-locate.offer-id")
public class LendoraAgreementOfferController {
  private static final String EVENT_TYPE = "LENDORA_AGREEMENT_ACCEPTED";

  private final LendoraLocateMapping mapping;
  private final UserRepository users;
  private final OutboxEventRepository outbox;
  private final LoanRequestSubmissionValidator validator;
  private final OutgoingEventService outgoing;
  private final ObjectMapper mapper;
  private final Clock clock;
  private final long offerId;
  private final String terms;

  public LendoraAgreementOfferController(
      LendoraLocateMapping mapping, UserRepository users, OutboxEventRepository outbox,
      LoanRequestSubmissionValidator validator, OutgoingEventService outgoing, ObjectMapper mapper,
      Clock clock, @Value("${app.lendora-locate.offer-id}") long offerId,
      @Value("${app.lendora-locate.offer-terms-json}") String terms) {
    this.mapping = mapping;
    this.users = users;
    this.outbox = outbox;
    this.validator = validator;
    this.outgoing = outgoing;
    this.mapper = mapper;
    this.clock = clock;
    this.offerId = offerId;
    this.terms = terms;
  }

  @GetMapping
  public Map<String, ?> offer(Authentication authentication) {
    owner(authentication);
    return Map.of("reference", mapping.mslaReference(), "terms", mapper.readTree(terms),
        "submitted", alreadySubmitted());
  }

  @PostMapping("/accept")
  @Transactional
  public Map<String, Boolean> accept(Authentication authentication) {
    owner(authentication);
    var owner = users.findFirstByOrganizationReferenceAndStatusOrderByUserIdAsc(
        mapping.borrowerReference(), UserStatus.ACTIVE).orElseThrow();
    users.findLockedByUserId(owner.getUserId()).orElseThrow();
    var reference = eventReference();
    if (outbox.findLockedByEventTypeAndCorrelationIdAndAggregateReference(
        EVENT_TYPE, reference, reference).isEmpty()) {
      outgoing.enqueue("LENDORA_AGREEMENT", EventEnvelope.builder()
          .eventId(UUID.randomUUID().toString()).eventType(EVENT_TYPE)
          .schemaVersion(1).producerService("BORROWER").destinationService("CUSTODIAN")
          .correlationId(reference).aggregateReference(reference).aggregateVersion(0L)
          .occurredAt(clock.instant()).senderOrganizationReference(mapping.borrowerReference())
          .receiverOrganizationReference(mapping.custodianReference())
          .payload(Map.of("lenderAgreementId", offerId)).build());
    }
    return Map.of("submitted", true);
  }

  private void owner(Authentication authentication) {
    var borrower = validator.requireBorrower(authentication);
    if (!mapping.borrowerReference().equals(borrower.getOrganizationReference())) {
      throw BorrowerException.missing("Lendora agreement offer not found");
    }
  }

  private String eventReference() {
    return "LENDORA-MSLA-" + offerId;
  }

  private boolean alreadySubmitted() {
    return outbox.findByEventTypeAndCorrelationIdAndAggregateReference(
        EVENT_TYPE, eventReference(), eventReference()).isPresent();
  }
}
