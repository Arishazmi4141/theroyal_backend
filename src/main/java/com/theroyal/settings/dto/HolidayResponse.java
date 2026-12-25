package com.theroyal.settings.dto;

import com.theroyal.settings.entity.Holiday;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record HolidayResponse(
    UUID publicId, LocalDate date, DayOfWeek weekday, String name, Instant createdAt) {

  public static HolidayResponse of(Holiday h) {
    return new HolidayResponse(
        h.getPublicId(),
        h.getHolidayDate(),
        h.getHolidayDate().getDayOfWeek(),
        h.getName(),
        h.getCreatedAt());
  }
}
