package com.theroyal.notification.repository;

import com.theroyal.notification.entity.Notification;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface NotificationRepository
    extends JpaRepository<Notification, Long>, JpaSpecificationExecutor<Notification> {

  Optional<Notification> findByPublicIdAndUserId(UUID publicId, Long userId);

  long countByUserIdAndReadAtIsNull(Long userId);

  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update Notification n set n.readAt = :at where n.userId = :userId and n.readAt is null")
  int markAllRead(@Param("userId") Long userId, @Param("at") Instant at);

  @Query(
      "select u.id from User u where u.role.code = :roleCode and u.status ="
          + " com.theroyal.user.entity.UserStatus.ACTIVE")
  List<Long> findActiveUserIdsByRole(@Param("roleCode") String roleCode);
}
