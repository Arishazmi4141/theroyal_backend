package com.theroyal.loan.settlement;

import com.theroyal.loan.dto.LoanResponse;
import java.math.BigDecimal;

/** Result of an interest waiver: the amount waived and the loan afterwards. */
public record WaiverResult(BigDecimal waived, LoanResponse loan) {}
