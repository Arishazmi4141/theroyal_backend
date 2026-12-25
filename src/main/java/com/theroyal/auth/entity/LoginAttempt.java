package com.theroyal.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/** One sign-in attempt (forensics). */
@Entity
@Immutable
@Table(name = "login_attempts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoginAttempt {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, length = 40)
  private String username;

  @Column(name = "user_id")
  private Long userId;

  @Column(length = 45)
  private String ip;

  @Column(nullable = false)
  private boolean success;

  @Column(nullable = false)
  private Instant at;

  public LoginAttempt(String username, Long userId, String ip, boolean success, Instant at) {
    this.username = username;
    this.userId = userId;
    this.ip = ip;
    this.success = success;
    this.at = at;
  }
}
