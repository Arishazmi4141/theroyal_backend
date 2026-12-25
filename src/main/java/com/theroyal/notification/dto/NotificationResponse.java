package com.theroyal.notification.dto;

import com.theroyal.notification.entity.Notification;
import java.time.Instant;
import java.util.UUID;

public record NotificationResponse(
    UUID publicId,
    String type,
    String title,
    String body,
    String link,
    boolean read,
    Instant readAt,
    Instant createdAt) {

  public static NotificationResponse of(Notification n) {
    return new NotificationResponse(
        n.getPublicId(),
        n.getType().name(),
        n.getTitle(),
        n.getBody(),
        n.getLink(),
        n.getReadAt() != null,
        n.getReadAt(),
        n.getCreatedAt());
  }
}
