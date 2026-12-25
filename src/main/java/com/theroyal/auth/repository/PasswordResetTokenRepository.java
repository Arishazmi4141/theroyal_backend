package com.theroyal.auth.repository;

import com.theroyal.auth.entity.PasswordResetToken;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PasswordResetTokenRepository extends JpaRepository<PasswordResetToken, Long> {

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select t from PasswordResetToken t where t.tokenHash = :hash")
  Optional<PasswordResetToken> findByTokenHashForUpdate(@Param("hash") String hash);

  Optional<PasswordResetToken> findByTokenHash(String hash);

  List<PasswordResetToken> findByUserIdAndUsedAtIsNull(Long userId);
}
