package com.theroyal.notification.service;

import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.notification.dto.MarkAllReadResponse;
import com.theroyal.notification.dto.NotificationResponse;
import com.theroyal.notification.dto.UnreadCountResponse;
import com.theroyal.notification.entity.Notification;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.repository.NotificationRepository;
import com.theroyal.user.entity.Role;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * In-app notifications (SYS-02). Other modules call {@link #notifyUser} / {@link #notifyAdmins}
 * inside their own transaction, so a notification exists only if the event it describes was
 * committed. A user only ever sees their own notifications.
 */
@Service
public class NotificationService {

  /** In-app paths only: never an external URL (no scheme, no {@code //}). */
  private static final Pattern LINK = Pattern.compile("^/(?!/)[A-Za-z0-9/_?=&.-]{0,199}$");

  private final NotificationRepository notifications;
  private final BusinessTime time;

  public NotificationService(NotificationRepository notifications, BusinessTime time) {
    this.notifications = notifications;
    this.time = time;
  }

  // ------------------------------------------------------------------ producers (internal)

  @Transactional(propagation = Propagation.MANDATORY)
  public void notifyUser(
      Long userId, NotificationType type, String title, String body, String link) {
    notifications.save(new Notification(userId, type, title(title), body(body), link(link)));
  }

  /** One notification per active admin. */
  @Transactional(propagation = Propagation.MANDATORY)
  public int notifyAdmins(NotificationType type, String title, String body, String link) {
    List<Long> admins = notifications.findActiveUserIdsByRole(Role.ADMIN);
    for (Long admin : admins) {
      notifyUser(admin, type, title, body, link);
    }
    return admins.size();
  }

  // ------------------------------------------------------------------ the recipient

  @Transactional(readOnly = true)
  public Page<NotificationResponse> mine(
      Long userId, Boolean unread, NotificationType type, Pageable pageable) {
    Specification<Notification> spec = (root, query, cb) -> cb.equal(root.get("userId"), userId);
    if (Boolean.TRUE.equals(unread)) {
      spec = spec.and((root, query, cb) -> cb.isNull(root.get("readAt")));
    } else if (Boolean.FALSE.equals(unread)) {
      spec = spec.and((root, query, cb) -> cb.isNotNull(root.get("readAt")));
    }
    if (type != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("type"), type));
    }
    return notifications.findAll(spec, pageable).map(NotificationResponse::of);
  }

  @Transactional(readOnly = true)
  public UnreadCountResponse unreadCount(Long userId) {
    return new UnreadCountResponse(notifications.countByUserIdAndReadAtIsNull(userId));
  }

  /** Someone else's notification is "not found" (D-10). */
  @Transactional
  public NotificationResponse markRead(Long userId, UUID publicId) {
    Notification n =
        notifications
            .findByPublicIdAndUserId(publicId, userId)
            .orElseThrow(() -> new NotFoundException("Notification"));
    n.markRead(time.now());
    return NotificationResponse.of(n);
  }

  @Transactional
  public MarkAllReadResponse markAllRead(Long userId) {
    return new MarkAllReadResponse(notifications.markAllRead(userId, time.now()));
  }

  private static String title(String title) {
    String t = Objects.requireNonNull(title, "title").strip();
    if (t.isEmpty()) {
      throw new IllegalArgumentException("notification title is blank");
    }
    return t.length() > 120 ? t.substring(0, 119) + "…" : t;
  }

  private static String body(String body) {
    if (body == null || body.isBlank()) {
      return null;
    }
    String b = body.strip();
    return b.length() > 500 ? b.substring(0, 499) + "…" : b;
  }

  private static String link(String link) {
    if (link == null) {
      return null;
    }
    if (!LINK.matcher(link).matches()) {
      throw new IllegalArgumentException("notification link must be an in-app path");
    }
    return link;
  }
}
