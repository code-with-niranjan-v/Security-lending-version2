package com.hexaware.borrower_service.integration;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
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
}
