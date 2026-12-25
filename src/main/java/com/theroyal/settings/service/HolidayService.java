package com.theroyal.settings.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.settings.dto.HolidayRequest;
import com.theroyal.settings.dto.HolidayResponse;
import com.theroyal.settings.entity.Holiday;
import com.theroyal.settings.repository.HolidayRepository;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Holiday calendar (A-29 tab 3). Only today or later can be added or removed: past days are part of
 * the collection history. Existing schedules never change when the calendar changes (spec §4.2);
 * the explicit "reschedule for holiday" action comes with the loan module.
 */
@Service
public class HolidayService {

  private static final long MAX_RANGE_DAYS = 3 * 366;

  private final HolidayRepository holidays;
  private final AuditService audit;
  private final BusinessTime time;

  public HolidayService(HolidayRepository holidays, AuditService audit, BusinessTime time) {
    this.holidays = holidays;
    this.audit = audit;
    this.time = time;
  }

  /** Default range: 1 January of this year to 31 December of next year. */
  @Transactional(readOnly = true)
  public List<HolidayResponse> list(LocalDate from, LocalDate to) {
    LocalDate start = from != null ? from : time.today().withDayOfYear(1);
    LocalDate end = to != null ? to : start.plusYears(2).withDayOfYear(1).minusDays(1);
    if (end.isBefore(start)) {
      throw ValidationFailedException.of("to", "must not be before 'from'");
    }
    if (ChronoUnit.DAYS.between(start, end) > MAX_RANGE_DAYS) {
      throw ValidationFailedException.of("to", "the range may cover at most 3 years");
    }
    return holidays.findByHolidayDateBetweenOrderByHolidayDateAsc(start, end).stream()
        .map(HolidayResponse::of)
        .toList();
  }

  /** Holiday dates on or after {@code from}, for schedule generation. */
  @Transactional(readOnly = true)
  public Set<LocalDate> datesFrom(LocalDate from) {
    return new HashSet<>(holidays.findDatesFrom(from));
  }

  @Transactional
  public HolidayResponse add(HolidayRequest r, AuthenticatedUser actor, ClientInfo client) {
    String name = Texts.clean(r.name());
    if (name == null) {
      throw ValidationFailedException.of("name", "must not be blank");
    }
    requireNotPast(r.date());
    if (holidays.existsByHolidayDate(r.date())) {
      throw new ConflictException("HOLIDAY_EXISTS", "This date is already a holiday");
    }
    Holiday holiday = holidays.saveAndFlush(new Holiday(r.date(), name, actor.userId()));
    audit.record(
        AuditEntry.of(AuditAction.HOLIDAY_ADDED)
            .actor(actor.userId(), actor.role())
            .entity("HOLIDAY", holiday.getHolidayDate().toString())
            .after(holiday.snapshot())
            .client(client)
            .build());
    return HolidayResponse.of(holiday);
  }

  @Transactional
  public void remove(UUID publicId, AuthenticatedUser actor, ClientInfo client) {
    Holiday holiday =
        holidays.findByPublicId(publicId).orElseThrow(() -> new NotFoundException("Holiday"));
    requireNotPast(holiday.getHolidayDate());
    holidays.delete(holiday);
    audit.record(
        AuditEntry.of(AuditAction.HOLIDAY_REMOVED)
            .actor(actor.userId(), actor.role())
            .entity("HOLIDAY", holiday.getHolidayDate().toString())
            .before(holiday.snapshot())
            .client(client)
            .build());
  }

  private void requireNotPast(LocalDate date) {
    if (date.isBefore(time.today())) {
      throw new BusinessRuleException(
          "HOLIDAY_IN_PAST", "Past days are part of the collection history and cannot be changed");
    }
  }
}
