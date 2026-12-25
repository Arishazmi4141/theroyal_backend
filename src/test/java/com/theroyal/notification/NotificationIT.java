package com.theroyal.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.service.NotificationService;
import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** SYS-02 in-app notifications: each user sees and marks only their own. */
class NotificationIT extends IntegrationTest {

  @Autowired NotificationService notifications;

  @Test
  void recipientListsCountsAndMarksRead() throws Exception {
    User collector = createUser(Role.EMPLOYEE, PASSWORD, false);
    User other = createUser(Role.EMPLOYEE, PASSWORD, false);
    notifications.notifyUser(
        collector.getId(),
        NotificationType.OVERDUE,
        "3 installments overdue",
        "Ravi K.",
        "/employee/pending");
    notifications.notifyUser(collector.getId(), NotificationType.SYSTEM, "Welcome", null, null);
    notifications.notifyUser(other.getId(), NotificationType.SYSTEM, "Not yours", null, null);
    em.flush();

    String token = tokenFor(collector, PASSWORD);
    call(get("/api/v1/me/notifications/unread-count").with(bearer(token)))
        .andExpect(jsonPath("$.data.unread").value(2));

    JsonNode list = body(call(get("/api/v1/me/notifications").with(bearer(token))));
    assertThat(list.get("meta").get("totalElements").asLong()).isEqualTo(2);
    assertThat(list.get("data"))
        .extracting(n -> n.get("title").asText())
        .containsExactlyInAnyOrder("3 installments overdue", "Welcome");

    call(get("/api/v1/me/notifications").param("type", "OVERDUE").with(bearer(token)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].link").value("/employee/pending"))
        .andExpect(jsonPath("$.data[0].read").value(false));

    String overdueId =
        body(call(get("/api/v1/me/notifications").param("type", "OVERDUE").with(bearer(token))))
            .get("data")
            .get(0)
            .get("publicId")
            .asText();
    call(post("/api/v1/me/notifications/" + overdueId + "/read").with(bearer(token)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.read").value(true));
    call(get("/api/v1/me/notifications").param("unread", "true").with(bearer(token)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].title").value("Welcome"));

    call(post("/api/v1/me/notifications/read-all").with(bearer(token)))
        .andExpect(jsonPath("$.data.marked").value(1));
    call(get("/api/v1/me/notifications/unread-count").with(bearer(token)))
        .andExpect(jsonPath("$.data.unread").value(0));
  }

  @Test
  void someoneElsesNotificationIsNotFound() throws Exception {
    User owner = createUser(Role.EMPLOYEE, PASSWORD, false);
    User intruder = createUser(Role.EMPLOYEE, PASSWORD, false);
    notifications.notifyUser(owner.getId(), NotificationType.SYSTEM, "Private", null, null);
    em.flush();
    String ownerToken = tokenFor(owner, PASSWORD);
    String id =
        body(call(get("/api/v1/me/notifications").with(bearer(ownerToken))))
            .get("data")
            .get(0)
            .get("publicId")
            .asText();

    String intruderToken = tokenFor(intruder, PASSWORD);
    call(post("/api/v1/me/notifications/" + id + "/read").with(bearer(intruderToken)))
        .andExpect(status().isNotFound());
    call(get("/api/v1/me/notifications").with(bearer(intruderToken)))
        .andExpect(jsonPath("$.data.length()").value(0));
    call(post("/api/v1/me/notifications/read-all").with(bearer(intruderToken)))
        .andExpect(jsonPath("$.data.marked").value(0));
    call(get("/api/v1/me/notifications/unread-count").with(bearer(ownerToken)))
        .andExpect(jsonPath("$.data.unread").value(1));
  }

  @Test
  void adminsAreNotifiedAndLinksStayInsideTheApp() throws Exception {
    User admin = createUser(Role.ADMIN, PASSWORD, false);
    int sent =
        notifications.notifyAdmins(
            NotificationType.READY_TO_CLOSE, "Loan ready to close", null, "/admin/loans/DL-1");
    assertThat(sent).isGreaterThanOrEqualTo(1);
    em.flush();
    call(get("/api/v1/me/notifications").with(bearer(tokenFor(admin, PASSWORD))))
        .andExpect(jsonPath("$.data[0].type").value("READY_TO_CLOSE"));

    assertThatThrownBy(() ->
            notifications.notifyUser(
                admin.getId(), NotificationType.SYSTEM, "x", null, "https://evil.example"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() ->
            notifications.notifyUser(
                admin.getId(), NotificationType.SYSTEM, "x", null, "//evil.example"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
