package com.hexaware.borrower_service.integration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/locates/{reference}/lendora-reservation")
@ConditionalOnProperty(name = "app.lendora-locate.enabled", havingValue = "true")
public class LendoraReservationController {
  private final LendoraReservationService reservations;
  private final LendoraLoanService loans;
  private final LendoraReturnService returns;

  public record Submission(@Positive long quantity) {}

  @GetMapping
  public ResponseEntity<LendoraReservationService.Summary> get(
      Authentication authentication, @PathVariable String reference) {
    var reservation = reservations.get(authentication, reference);
    return reservation == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(reservation);
  }

  @PostMapping
  public LendoraReservationService.Summary submit(
      Authentication authentication, @PathVariable String reference, @Valid @RequestBody Submission body) {
    return reservations.submit(authentication, reference, body.quantity());
  }
  public record LoanSubmission(
      @Positive long quantity,
      @NotNull @Positive @Digits(integer = 18, fraction = 6) BigDecimal cashCollateral,
      Instant maturityAt) {}

  @GetMapping("/loan")
  public ResponseEntity<LendoraLoanService.Summary> loan(
      Authentication authentication, @PathVariable String reference) {
    var loan = loans.get(authentication, reference);
    return loan == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(loan);
  }

  @PostMapping("/loan")
  public LendoraLoanService.Summary submitLoan(
      Authentication authentication, @PathVariable String reference, @Valid @RequestBody LoanSubmission body) {
    return loans.submit(authentication, reference, body.quantity(), body.cashCollateral(), body.maturityAt());
  }

  @GetMapping("/loan/returns")
  public LendoraReturnService.Summary returns(Authentication authentication, @PathVariable String reference) {
    return returns.get(authentication, reference);
  }

  @PostMapping("/loan/returns")
  public LendoraReturnService.Entry submitReturn(
      Authentication authentication, @PathVariable String reference,
      @RequestHeader("Idempotency-Key") String requestReference, @Valid @RequestBody Submission body) {
    return returns.submit(authentication, reference, requestReference, body.quantity());
  }
}
