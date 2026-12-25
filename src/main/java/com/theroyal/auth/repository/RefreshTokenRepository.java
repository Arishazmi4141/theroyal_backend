package com.theroyal.auth.repository;

import com.theroyal.auth.entity.RefreshToken;
import com.theroyal.auth.entity.RefreshTokenRevokeReason;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

  /** Row lock: two refreshes with the same token are serialised, the second sees it rotated. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select t from RefreshToken t where t.tokenHash = :hash")
  Optional<RefreshToken> findByTokenHashForUpdate(@Param("hash") String hash);

  Optional<RefreshToken> findByTokenHash(String hash);

  List<RefreshToken> findByFamilyIdOrderByIdAsc(UUID familyId);

  @Modifying(flushAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now, t.revokeReason = :reason"
          + " where t.familyId = :familyId and t.revokedAt is null")
  int revokeFamily(
      @Param("familyId") UUID familyId,
      @Param("now") Instant now,
      @Param("reason") RefreshTokenRevokeReason reason);

  @Modifying(flushAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now, t.revokeReason = :reason"
          + " where t.userId = :userId and t.revokedAt is null")
  int revokeAllForUser(
      @Param("userId") long userId,
      @Param("now") Instant now,
      @Param("reason") RefreshTokenRevokeReason reason);

  @Modifying(flushAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now, t.revokeReason = :reason"
          + " where t.userId = :userId and t.familyId <> :keepFamily and t.revokedAt is null")
  int revokeOtherFamilies(
      @Param("userId") long userId,
      @Param("keepFamily") UUID keepFamily,
      @Param("now") Instant now,
      @Param("reason") RefreshTokenRevokeReason reason);

  @Modifying(flushAutomatically = true)
  @Query(
      "update RefreshToken t set t.revokedAt = :now, t.revokeReason = :reason"
          + " where t.revokedAt is null")
  int revokeEverything(@Param("now") Instant now, @Param("reason") RefreshTokenRevokeReason reason);
}
