package com.theroyal.settings.repository;

import com.theroyal.settings.entity.Holiday;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface HolidayRepository extends JpaRepository<Holiday, Long> {

  Optional<Holiday> findByPublicId(UUID publicId);

  boolean existsByHolidayDate(LocalDate date);

  List<Holiday> findByHolidayDateBetweenOrderByHolidayDateAsc(LocalDate from, LocalDate to);

  @Query("select h.holidayDate from Holiday h where h.holidayDate >= :from order by h.holidayDate")
  List<LocalDate> findDatesFrom(@Param("from") LocalDate from);
}
