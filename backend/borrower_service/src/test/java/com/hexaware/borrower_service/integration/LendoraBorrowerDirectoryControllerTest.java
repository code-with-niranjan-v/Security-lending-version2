package com.hexaware.borrower_service.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.hexaware.borrower_service.entity.User;
import com.hexaware.borrower_service.enums.UserStatus;
import com.hexaware.borrower_service.repository.UserRepository;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.server.ResponseStatusException;

class LendoraBorrowerDirectoryControllerTest {
  @Test
  void listsNewOrganizationsOnlyForTheLenderHost() throws Exception {
    var users = mock(UserRepository.class);
    var controller = new LendoraBorrowerDirectoryController("192.0.2.10", users);
    var request = new MockHttpServletRequest();
    request.setRemoteAddr("192.0.2.20");
    request.addHeader("X-Forwarded-For", "192.0.2.10");
    assertEquals(403, assertThrows(ResponseStatusException.class, () -> controller.organizations(request))
        .getStatusCode().value());
    verifyNoInteractions(users);

    request.setRemoteAddr("192.0.2.10");
    when(users.findDistinctOrganizationReferencesByStatus(UserStatus.ACTIVE))
        .thenReturn(List.of(), List.of("BOR-NEW", "BOR-OTHER"));
    when(users.findFirstByOrganizationReferenceAndStatusOrderByUserIdAsc("BOR-NEW", UserStatus.ACTIVE))
        .thenReturn(Optional.of(User.builder().userId(1L).organizationName("New borrower").build()));
    when(users.findFirstByOrganizationReferenceAndStatusOrderByUserIdAsc("BOR-OTHER", UserStatus.ACTIVE))
        .thenReturn(Optional.of(User.builder().userId(2L).organizationName("Other borrower").build()));

    assertTrue(controller.organizations(request).isEmpty());
    assertEquals(List.of(
        new LendoraBorrowerDirectoryController.BorrowerOrganization(1L, "BOR-NEW", "New borrower"),
        new LendoraBorrowerDirectoryController.BorrowerOrganization(2L, "BOR-OTHER", "Other borrower")),
        controller.organizations(request));
  }
}
