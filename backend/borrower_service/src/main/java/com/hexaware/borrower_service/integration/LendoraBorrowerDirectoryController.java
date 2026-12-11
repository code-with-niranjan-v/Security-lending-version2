package com.hexaware.borrower_service.integration;

import com.hexaware.borrower_service.enums.UserStatus;
import com.hexaware.borrower_service.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnProperty(name = "version2.lender-directory-host")
public class LendoraBorrowerDirectoryController {
  private final InetAddress[] lenderAddresses;
  private final UserRepository users;

  public LendoraBorrowerDirectoryController(
      @Value("${version2.lender-directory-host}") String lenderHost, UserRepository users)
      throws UnknownHostException {
    this.lenderAddresses = InetAddress.getAllByName(lenderHost);
    this.users = users;
  }

  public record BorrowerOrganization(long directoryId, String reference, String name) {}

  @GetMapping("/internal/version2/borrower-organization")
  @Transactional(readOnly = true)
  public List<BorrowerOrganization> organizations(HttpServletRequest request)
      throws UnknownHostException {
    var remote = InetAddress.getByName(request.getRemoteAddr());
    if (Arrays.stream(lenderAddresses).noneMatch(remote::equals)) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Request did not come from the configured lender");
    }
    return users.findDistinctOrganizationReferencesByStatus(UserStatus.ACTIVE).stream()
        .map(this::organization).toList();
  }

  private BorrowerOrganization organization(String reference) {
    var user = users.findFirstByOrganizationReferenceAndStatusOrderByUserIdAsc(reference, UserStatus.ACTIVE)
        .orElseThrow();
    String name = user.getOrganizationName();
    return new BorrowerOrganization(user.getUserId(), reference, name == null || name.isBlank()
        ? reference : name.substring(0, Math.min(name.length(), 160)));
  }
}
