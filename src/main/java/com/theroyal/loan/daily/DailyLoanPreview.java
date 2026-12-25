package com.theroyal.loan.daily;

import com.theroyal.customer.dto.CustomerBrief;
import com.theroyal.employee.dto.EmployeeBrief;
import com.theroyal.loan.dto.LoanResponse;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

/**
 * The backend-computed terms shown before the admin confirms (A-09 review step). Nothing is saved;
 * creation recomputes everything.
 */
public record DailyLoanPreview(
    CustomerBrief customer,
    LoanResponse.ProductBrief product,
    EmployeeBrief collector,
    BigDecimal principal,
    BigDecimal interest,
    BigDecimal interestPercent,
    BigDecimal totalPayable,
    BigDecimal installmentAmount,
    BigDecimal lastInstallmentAmount,
    int installmentCount,
    List<DayOfWeek> collectionDays,
    int graceDays,
    LocalDate disbursementDate,
    String disbursementMethod,
    LocalDate firstDueDate,
    LocalDate expectedEndDate,
    List<LocalDate> holidaysSkipped,
    List<Warning> warnings,
    List<Line> schedulePreview) {

  /** Something the admin must explicitly acknowledge before creating the loan. */
  public record Warning(String code, String message) {}

  /** First 10 and last 3 installments. */
  public record Line(int seq, LocalDate dueDate, BigDecimal amount) {}
}
