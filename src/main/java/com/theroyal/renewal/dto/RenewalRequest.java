package com.theroyal.renewal.dto;

import com.theroyal.loan.daily.DailyLoanRequest;
import com.theroyal.loan.monthly.MonthlyLoanRequest;
import com.theroyal.loan.weekly.WeeklyLoanRequest;
import com.theroyal.renewal.entity.RenewalMode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * POST /loans/{loanNumber}/renewal[/preview] (A-20). The new loan is of the same type as the old
 * one: exactly one of {@code daily}, {@code weekly} and {@code monthly} carries its terms, exactly
 * as the type's create request (same customer; disbursed today; warnings acknowledged there).
 *
 * @param interestWaiver carry-forward only: contract interest of the old loan that is forgiven (at
 *     most its interest still owed)
 */
public record RenewalRequest(
    @NotNull RenewalMode mode,
    @DecimalMin("0.00") @Digits(integer = 12, fraction = 2) BigDecimal interestWaiver,
    @NotBlank @Size(min = 5, max = 300) String reason,
    @Valid DailyLoanRequest daily,
    @Valid WeeklyLoanRequest weekly,
    @Valid MonthlyLoanRequest monthly) {}
