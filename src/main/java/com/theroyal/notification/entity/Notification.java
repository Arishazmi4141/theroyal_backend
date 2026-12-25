package com.theroyal.notification.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

/** An in-app message for one user. */
@Entity
@Table(name = "notifications")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Notification {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, unique = true, updatable = false)
  private UUID publicId;

  @Column(name = "user_id", nullable = false, updatable = false)
  private Long userId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30, updatable = false)
  private NotificationType type;

  @Column(nullable = false, length = 120, updatable = false)
  private String title;

  @Column(length = 500, updatable = false)
  private String body;

  @Column(length = 200, updatable = false)
  private String link;

  @Column(name = "read_at")
  private Instant readAt;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  public Notification(Long userId, NotificationType type, String title, String body, String link) {
    this.publicId = UUID.randomUUID();
    this.userId = Objects.requireNonNull(userId);
    this.type = Objects.requireNonNull(type);
    this.title = Objects.requireNonNull(title);
    this.body = body;
    this.link = link;
  }

  public void markRead(Instant at) {
    if (readAt == null) {
      readAt = at;
    }
  }
}
