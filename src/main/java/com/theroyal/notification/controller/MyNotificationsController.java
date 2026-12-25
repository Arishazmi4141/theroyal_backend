package com.theroyal.notification.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.notification.dto.MarkAllReadResponse;
import com.theroyal.notification.dto.NotificationResponse;
import com.theroyal.notification.dto.UnreadCountResponse;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.service.NotificationService;
import com.theroyal.security.AuthenticatedUser;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own notifications (docs/07 §2.1, A-28, E-14): the user comes from the token. */
@RestController
@RequestMapping("/api/v1/me/notifications")
public class MyNotificationsController {

  private static final Map<String, String> SORT_FIELDS = Map.of("createdAt", "createdAt");

  private final NotificationService notifications;

  public MyNotificationsController(NotificationService notifications) {
    this.notifications = notifications;
  }

  @PreAuthorize("hasAuthority('NOTIFICATION_SELF')")
  @GetMapping
  public ApiResponse<List<NotificationResponse>> list(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam(required = false) Boolean unread,
      @RequestParam(required = false) NotificationType type,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        notifications.mine(
            me.userId(),
            unread,
            type,
            Paging.of(
                page,
                size,
                sort,
                SORT_FIELDS,
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")))));
  }

  @PreAuthorize("hasAuthority('NOTIFICATION_SELF')")
  @GetMapping("/unread-count")
  public ApiResponse<UnreadCountResponse> unreadCount(
      @AuthenticationPrincipal AuthenticatedUser me) {
    return ApiResponse.ok(notifications.unreadCount(me.userId()));
  }

  @PreAuthorize("hasAuthority('NOTIFICATION_SELF')")
  @PostMapping("/{id}/read")
  public ApiResponse<NotificationResponse> markRead(
      @AuthenticationPrincipal AuthenticatedUser me, @PathVariable UUID id) {
    return ApiResponse.ok(notifications.markRead(me.userId(), id));
  }

  @PreAuthorize("hasAuthority('NOTIFICATION_SELF')")
  @PostMapping("/read-all")
  public ApiResponse<MarkAllReadResponse> markAllRead(
      @AuthenticationPrincipal AuthenticatedUser me) {
    return ApiResponse.ok(notifications.markAllRead(me.userId()));
  }
}
