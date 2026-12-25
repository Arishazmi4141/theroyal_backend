package com.theroyal.loan.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.theroyal.customer.dto.CustomerBrief;
import com.theroyal.loan.calculation.Schedule;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The backend-computed terms of a weekly or monthly loan, shown before the admin confirms (A-13,
 * A-16). Nothing is saved; creation recomputes everything. The full schedule is returned (weekly
 * and monthly schedules are short), with every due date that moved off a holiday.
 *
 * @param ratePercent the flat rate for the tenure (weekly RATE mode) or % per month (MONTHLY_RATE)
 * @param months the months of interest (MONTHLY_RATE only)
 * @param termDays bullet term in days (monthly BULLET only)
 */
public record TermLoanPreview(
    CustomerBrief customer,
    LoanResponse.ProductBrief product,
    String loanType,
    String pricingModel,
    String inputMode,
    String repaymentType,
    BigDecimal principal,
    BigDecimal interest,
    BigDecimal interestPercent,
    BigDecimal totalPayable,
    @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal ratePercent,
    @JsonInclude(JsonInclude.Include.NON_NULL) Integer months,
    BigDecimal installmentAmount,
    BigDecimal lastInstallmentAmount,
    int installmentCount,
    @JsonInclude(JsonInclude.Include.NON_NULL) Integer termDays,
    int graceDays,
    LocalDate disbursementDate,
    String disbursementMethod,
    LocalDate firstDueDate,
    LocalDate expectedEndDate,
    List<Shift> dueDateShifts,
    List<Warning> warnings,
    List<Line> schedule) {

  /** Something the admin must explicitly acknowledge before creating the loan. */
  public record Warning(String code, String message) {}

  /** One installment of the schedule. */
  public record Line(int seq, LocalDate dueDate, BigDecimal amount) {}

  /** A due date moved forward because its regular date was a holiday (spec §4.3, §4.4). */
  public record Shift(int seq, LocalDate regularDate, LocalDate dueDate) {}

  /** Due dates that differ from their regular (anchor) dates. */
  public static List<Shift> shifts(List<LocalDate> anchors, Schedule schedule) {
    List<Shift> shifts = new ArrayList<>();
    for (Schedule.Line l : schedule.lines()) {
      LocalDate anchor = anchors.get(l.seq() - 1);
      if (!anchor.equals(l.dueDate())) {
        shifts.add(new Shift(l.seq(), anchor, l.dueDate()));
      }
    }
    return shifts;
  }

  public static List<Line> lines(Schedule schedule) {
    return schedule.lines().stream().map(l -> new Line(l.seq(), l.dueDate(), l.amount())).toList();
  }

  public static List<Warning> warnings(Map<String, String> warnings) {
    return warnings.entrySet().stream().map(e -> new Warning(e.getKey(), e.getValue())).toList();
  }
}
