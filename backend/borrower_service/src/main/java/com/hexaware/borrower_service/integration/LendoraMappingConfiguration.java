package com.hexaware.borrower_service.integration;

import com.hexaware.borrower_service.enums.UserStatus;
import com.hexaware.borrower_service.repository.UserRepository;
import jakarta.validation.Validator;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.lendora-locate.enabled", havingValue = "true")
public class LendoraMappingConfiguration {
  @Bean
  LendoraLocateMapping lendoraLocateMapping(Environment environment, UserRepository users, Validator validator) {
    var mapping = Binder.get(environment).bind("app.lendora-locate", LendoraLocateMapping.class)
        .orElseThrow(() -> new IllegalStateException("Missing Lendora integration mapping"));
    if (mapping.securities() == null && environment.containsProperty("app.lendora-locate.offer-id")) {
      mapping = new LendoraLocateMapping(
          mapping.borrowerReference(), mapping.custodianReference(), mapping.mslaReference(),
          mapping.organizationId(), mapping.mslaId(), mapping.lenderExternalId(), mapping.effectiveDate(),
          mapping.expiryDate(), mapping.currency(), java.util.Map.of(), mapping.responsesTopic());
    }
    if (mapping.borrowerReference() == null || mapping.borrowerReference().isBlank()) {
      var organizations = users.findDistinctOrganizationReferencesByStatus(UserStatus.ACTIVE);
      if (organizations.size() != 1) {
        throw new IllegalStateException(
            "Automatic Lendora setup needs exactly one active borrower organization in borrower_db");
      }
      mapping = new LendoraLocateMapping(
          organizations.get(0), mapping.custodianReference(), mapping.mslaReference(),
          mapping.organizationId(), mapping.mslaId(), mapping.lenderExternalId(), mapping.effectiveDate(),
          mapping.expiryDate(), mapping.currency(), mapping.securities(), mapping.responsesTopic());
    }
    var invalid = validator.validate(mapping);
    if (!invalid.isEmpty()) {
      var fields = invalid.stream().map(issue -> issue.getPropertyPath().toString()).sorted().toList();
      throw new IllegalStateException("Invalid Lendora integration mapping fields: " + fields);
    }
    if (mapping.securities().isEmpty() && !environment.containsProperty("app.lendora-locate.offer-id")) {
      throw new IllegalStateException("No securities in the Lendora integration mapping");
    }
    return mapping;
  }
}
