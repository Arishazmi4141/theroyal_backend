package com.theroyal.loan.reschedule;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.repository.PaymentRecords;
import com.theroyal.collection.service.LoanCacheRefresher;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.loan.calculation.HolidayShift;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.Schedule;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.ScheduleVersion;
import com.theroyal.loan.repository.InstallmentWriter;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.repository.ScheduleVersionRepository;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.LoanQueryService.LoanState;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.settings.entity.Holiday;
import com.theroyal.settings.repository.HolidayRepository;
import com.theroyal.settings.service.HolidayService;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * "Reschedule for holiday" (spec §5.1, D-51, A-29): a holiday added after schedules were made
 * changes nothing on its own. This lists the ACTIVE loans with an open installment on the holiday
 * and, on request, moves them all in one audited action ({@link HolidayShift}): each moved loan
 * gets a schedule version of reason HOLIDAY_RESCHEDULE. A loan that cannot be moved is listed with
 * the reason and left as it is. Running it again moves nothing.
 */
@Service
public class HolidayRescheduleService {

  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd-MM-yyyy");

  /** ACTIVE loans with an unpaid live installment due on the date. */
  private static final String AFFECTED =
      """
      SELECT DISTINCT l.id
        FROM loan_installments i
        JOIN loan_accounts l ON l.id = i.loan_id
       WHERE l.status = 'ACTIVE' AND i.due_date = :date
         AND i.superseded_by_version_id IS NULL
         AND i.allocated_amount + i.waived_amount < i.expected_amount
      """;

  private record Planned(
      LoanAccount loan,
      LoanState state,
      HolidayShift.Result shift,
      String conflict,
      LocalDate endBefore) {}

  private final HolidayRepository holidayRepository;
  private final HolidayService holidays;
  private final LoanAccountRepository loans;
  private final CustomerRepository customers;
  private final ScheduleVersionRepository versions;
  private final InstallmentWriter installmentWriter;
  private final LoanQueryService loanQueries;
  private final LoanCacheRefresher refresher;
  private final RescheduleService reschedules;
  private final PaymentRecords records;
  private final NamedParameterJdbcTemplate jdbc;
  private final AuditService audit;
  private final BusinessTime time;

  public HolidayRescheduleService(
      HolidayRepository holidayRepository,
      HolidayService holidays,
      LoanAccountRepository loans,
      CustomerRepository customers,
      ScheduleVersionRepository versions,
      InstallmentWriter installmentWriter,
      LoanQueryService loanQueries,
      LoanCacheRefresher refresher,
      RescheduleService reschedules,
      PaymentRecords records,
      NamedParameterJdbcTemplate jdbc,
      AuditService audit,
      BusinessTime time) {
    this.holidayRepository = holidayRepository;
    this.holidays = holidays;
    this.loans = loans;
    this.customers = customers;
    this.versions = versions;
    this.installmentWriter = installmentWriter;
    this.loanQueries = loanQueries;
    this.refresher = refresher;
    this.reschedules = reschedules;
    this.records = records;
    this.jdbc = jdbc;
    this.audit = audit;
    this.time = time;
  }

  @Transactional(readOnly = true)
  public HolidayReschedule preview(UUID holidayId) {
    Holiday h = requireUpcoming(holidayId);
    List<LoanAccount> affected = loans.findByIdIn(affectedIds(h.getHolidayDate()));
    return response(h, plan(h, affected), Map.of());
  }

  /** Moves every affected loan that can be moved; all or nothing. */
  @Transactional
  public HolidayReschedule apply(
      UUID holidayId, HolidayRescheduleRequest body, AuthenticatedUser me, ClientInfo client) {
    Holiday h = requireUpcoming(holidayId);
    List<Long> ids = affectedIds(h.getHolidayDate());
    List<LoanAccount> locked =
        ids.isEmpty() ? List.of() : loans.findByIdInForUpdate(ids.stream().sorted().toList());
    List<Planned> plans = plan(h, locked);
    String note = Texts.clean(body == null ? null : body.note());
    LocalDate today = time.today();
    Map<Long, Integer> applied = new LinkedHashMap<>();
    for (Planned p : plans) {
      if (p.conflict() == null) {
        applied.put(p.loan().getId(), move(h, p, note, me, client, today));
      }
    }
    HolidayReschedule result = response(h, plans, applied);
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("date", h.getHolidayDate().toString());
    details.put("name", h.getName());
    details.put("moved", result.ready());
    details.put("conflicts", result.conflicts());
    details.put(
        "loans",
        result.loans().stream()
            .map(l ->
                l.loanNumber()
                    + ":"
                    + l.status()
                    + (l.conflict() == null ? "" : ":" + l.conflict()))
            .toList());
    if (note != null) {
      details.put("note", note);
    }
    audit.record(
        AuditEntry.of(AuditAction.HOLIDAY_RESCHEDULE_APPLIED)
            .actor(me.userId(), me.role())
            .entity("HOLIDAY", h.getPublicId().toString())
            .after(details)
            .client(client)
            .build());
    return result;
  }

  private int move(
      Holiday h, Planned p, String note, AuthenticatedUser me, ClientInfo client, LocalDate today) {
    LoanAccount loan = p.loan();
    HolidayShift.Result shift = p.shift();
    int versionNo = reschedules.nextVersionNo(loan);
    String versionNote =
        "Holiday "
            + h.getHolidayDate().format(DAY)
            + " ("
            + h.getName()
            + ")"
            + (note == null ? "" : ". " + note);
    ScheduleVersion version =
        versions.saveAndFlush(
            new ScheduleVersion(
                loan.getId(),
                versionNo,
                ScheduleVersion.Reason.HOLIDAY_RESCHEDULE,
                h.getHolidayDate(),
                loan.getInstallmentAmount(),
                shift.moves().size(),
                shift.movedTotal(),
                versionNote.length() > 500 ? versionNote.substring(0, 500) : versionNote,
                me.userId()));
    Map<Long, Installment> rows =
        p.state().rows().stream()
            .collect(Collectors.toMap(Installment::getId, Function.identity()));
    List<Long> superseded = new ArrayList<>();
    List<Schedule.Line> lines = new ArrayList<>();
    for (HolidayShift.Move m : shift.moves()) {
      rows.get(m.installmentId()).supersede(version.getId());
      superseded.add(m.installmentId());
      lines.add(new Schedule.Line(m.seq(), m.newDate(), m.amount()));
    }
    loans.flush();
    installmentWriter.insert(loan.getId(), version.getId(), lines);
    loan.reschedule(
        loan.getInstallmentAmount(),
        shift.lastInstallmentAmount() != null
            ? shift.lastInstallmentAmount()
            : loan.getLastInstallmentAmount(),
        loan.getInstallmentCount(),
        shift.expectedEndDate(),
        me.userId());
    refresher.refresh(loan, superseded, today);

    Map<String, Object> after = new LinkedHashMap<>();
    after.put("scheduleVersion", versionNo);
    after.put("reason", "HOLIDAY");
    after.put("holiday", h.getHolidayDate().toString());
    after.put("movedInstallments", shift.moves().size());
    after.put("movedTotal", shift.movedTotal().toPlainString());
    after.put("expectedEndDate", shift.expectedEndDate().toString());
    audit.record(
        AuditEntry.of(AuditAction.LOAN_RESCHEDULED)
            .actor(me.userId(), me.role())
            .entity("LOAN", loan.getLoanNumber())
            .before(Map.of("expectedEndDate", p.endBefore().toString()))
            .after(after)
            .client(client)
            .build());
    return versionNo;
  }

  // ------------------------------------------------------------------ planning

  private List<Planned> plan(Holiday h, List<LoanAccount> affected) {
    LocalDate date = h.getHolidayDate();
    Set<LocalDate> upcoming = holidays.datesFrom(date);
    List<Planned> out = new ArrayList<>();
    for (LoanAccount loan :
        affected.stream().sorted(Comparator.comparing(LoanAccount::getLoanNumber)).toList()) {
      LoanState state = loanQueries.state(loan);
      Optional<HolidayShift.Result> shift =
          HolidayShift.calculate(
              state.snapshots(),
              loan.getLoanType(),
              loan.getLoanType() == LoanType.DAILY ? loan.collectionDaySet() : null,
              date,
              upcoming);
      if (shift.isEmpty()) {
        continue;
      }
      String conflict = shift.get().conflict();
      if (conflict == null && records.hasPendingReversalRequest(loan.getId())) {
        conflict = "PENDING_REVERSAL_REQUEST";
      }
      out.add(new Planned(loan, state, shift.get(), conflict, loan.getExpectedEndDate()));
    }
    return out;
  }

  private List<Long> affectedIds(LocalDate date) {
    return jdbc.queryForList(AFFECTED, Map.of("date", date), Long.class);
  }

  private Holiday requireUpcoming(UUID id) {
    Holiday h =
        holidayRepository.findByPublicId(id).orElseThrow(() -> new NotFoundException("Holiday"));
    if (h.getHolidayDate().isBefore(time.today())) {
      throw new BusinessRuleException(
          "HOLIDAY_IN_PAST", "Past days are collection history and are not rescheduled");
    }
    return h;
  }

  private HolidayReschedule response(Holiday h, List<Planned> plans, Map<Long, Integer> applied) {
    Map<Long, Customer> byId =
        customers
            .findAllById(
                plans.stream().map(p -> p.loan().getCustomerId()).collect(Collectors.toSet()))
            .stream()
            .collect(Collectors.toMap(Customer::getId, Function.identity()));
    List<HolidayReschedule.LoanShift> rows = new ArrayList<>();
    int ready = 0;
    int conflicts = 0;
    for (Planned p : plans) {
      LoanAccount loan = p.loan();
      Customer c = byId.get(loan.getCustomerId());
      boolean conflict = p.conflict() != null;
      if (conflict) {
        conflicts++;
      } else {
        ready++;
      }
      rows.add(
          new HolidayReschedule.LoanShift(
              loan.getLoanNumber(),
              loan.getLoanType().name(),
              c.getCustomerRef(),
              c.getFullName(),
              conflict ? "CONFLICT" : applied.isEmpty() ? "READY" : "APPLIED",
              p.conflict(),
              conflict ? message(p.conflict()) : null,
              applied.get(loan.getId()),
              conflict ? null : p.shift().movedTotal(),
              p.endBefore(),
              conflict ? null : p.shift().expectedEndDate(),
              conflict
                  ? List.of()
                  : p.shift().moves().stream()
                      .map(m ->
                          new HolidayReschedule.Move(m.seq(), m.oldDate(), m.newDate(), m.amount()))
                      .toList()));
    }
    return new HolidayReschedule(
        h.getPublicId(), h.getHolidayDate(), h.getName(), ready, conflicts, List.copyOf(rows));
  }

  private static String message(String conflict) {
    return switch (conflict) {
      case HolidayShift.NEXT_DUE_CONFLICT ->
          "The next day without a holiday is not before the following installment: reschedule this"
              + " loan by hand";
      case "PENDING_REVERSAL_REQUEST" ->
          "A reversal request on this loan is waiting for a decision";
      default -> conflict;
    };
  }
}
