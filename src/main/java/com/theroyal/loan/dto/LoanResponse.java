package com.theroyal.loan.dto;

import com.theroyal.customer.dto.CustomerBrief;
import com.theroyal.employee.dto.EmployeeBrief;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Admin view of a loan (A-10): contract, principal/interest split and balances. {@code closedAt}
 * and {@code closureNote} are set for CLOSED and RENEWED loans, {@code writtenOffAt} for
 * WRITTEN_OFF, {@code cancelledAt} and {@code cancelReason} for CANCELLED.
 */
public record LoanResponse(
    UUID publicId,
    String loanNumber,
    String loanType,
    String status,
    CustomerBrief customer,
    EmployeeBrief collector,
    ProductBrief product,
    String pricingModel,
    String inputMode,
    BigDecimal ratePercent,
    String repaymentType,
    Integer termDays,
    BigDecimal principal,
    BigDecimal topupPrincipal,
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
    LoanBalances balances,
    BigDecimal principalRecovered,
    BigDecimal interestRecognized,
    BigDecimal principalOutstanding,
    BigDecimal interestOutstanding,
    BigDecimal interestWaived,
    BigDecimal principalWrittenOff,
    boolean readyToClose,
    Instant closedAt,
    String closureNote,
    Instant writtenOffAt,
    Instant cancelledAt,
    String cancelReason,
    String notes,
    Instant createdAt,
    long version) {

  /** The product a loan was made from (its terms were copied at creation). */
  public record ProductBrief(String code, String name) {}
}
