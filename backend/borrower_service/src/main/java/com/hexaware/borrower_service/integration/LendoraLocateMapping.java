package com.hexaware.borrower_service.integration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.lendora-locate")
public record LendoraLocateMapping(
    @NotBlank String borrowerReference,
    @DefaultValue("LENDER_DEMO") @NotBlank String custodianReference,
    @NotBlank String mslaReference,
    @DefaultValue("1") @Positive long organizationId,
    @Positive long mslaId,
    @DefaultValue("LENDER_DEMO") @NotBlank String lenderExternalId,
    @NotNull LocalDate effectiveDate,
    @NotNull LocalDate expiryDate,
    @DefaultValue("INR") @NotBlank String currency,
    @NotEmpty Map<@NotBlank String, @Valid Security> securities,
    @DefaultValue("sec-lending-responses") @NotBlank String responsesTopic) {
  public record Security(
      @Positive long lenderId, @NotBlank String symbol, @NotBlank String name,
      @NotBlank String assetType) {}
}
