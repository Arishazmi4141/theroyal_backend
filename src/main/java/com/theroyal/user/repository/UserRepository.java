package com.theroyal.user.repository;

import com.theroyal.user.SessionState;
import com.theroyal.user.entity.User;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, Long> {

  Optional<User> findByUsername(String username);

  Optional<User> findByPublicId(UUID publicId);

  /** Row lock for sign-in: concurrent wrong passwords must all be counted. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u from User u join fetch u.role where u.username = :username")
  Optional<User> findByUsernameForUpdate(@Param("username") String username);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u from User u join fetch u.role where u.id = :id")
  Optional<User> findByIdForUpdate(@Param("id") long id);

  @Query(
      "select new com.theroyal.user.SessionState(u.id, u.status, u.tokenVersion)"
          + " from User u where u.publicId = :publicId")
  Optional<SessionState> findSessionState(@Param("publicId") UUID publicId);

  boolean existsByUsername(String username);

  @Query("select count(u) > 0 from User u where u.role.code = :roleCode")
  boolean existsByRoleCode(@Param("roleCode") String roleCode);

  /** Emergency: every access token in circulation stops working (docs/08 §8). */
  @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
  @Query("update User u set u.tokenVersion = u.tokenVersion + 1")
  int invalidateAllSessions();
}
