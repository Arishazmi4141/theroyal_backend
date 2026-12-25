package com.theroyal.settings.repository;

import com.theroyal.settings.entity.SystemSetting;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface SystemSettingRepository extends JpaRepository<SystemSetting, String> {

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select s from SystemSetting s where s.settingKey = :key")
  Optional<SystemSetting> findByKeyForUpdate(@Param("key") String key);
}
