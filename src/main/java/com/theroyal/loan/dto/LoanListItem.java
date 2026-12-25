package com.theroyal.loan.dto;

import com.theroyal.employee.dto.EmployeeBrief;
import java.math.BigDecimal;
import java.time.LocalDate;

/** A row of the loans table (A-08). Balances are live for the as-of date. */
public record LoanListItem(
    String loanNumber,
    String loanType,
    String status,
    String customerRef,
    String customerName,
    EmployeeBrief collector,
    BigDecimal principal,
    BigDecimal totalPayable,
    BigDecimal installmentAmount,
    LocalDate disbursementDate,
    LocalDate expectedEndDate,
    LoanBalances balances) {}
