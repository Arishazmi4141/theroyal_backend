package com.theroyal.loanproduct.dto;

import com.theroyal.loanproduct.entity.LoanProduct;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A loan product; amounts and rates as strings (D-32). */
public record LoanProductResponse(
    UUID publicId,
    String code,
    String name,
    String description,
    String loanType,
    String pricingModel,
    String repaymentType,
    Integer defaultInstallmentCount,
    BigDecimal defaultRatePercent,
    BigDecimal maxInterestPercent,
    Integer defaultTermDays,
    List<DayOfWeek> collectionDays,
    int graceDays,
    BigDecimal minPrincipal,
    BigDecimal maxPrincipal,
    String status,
    Instant createdAt,
    Instant updatedAt,
    long version) {

  public static LoanProductResponse of(LoanProduct p) {
    return new LoanProductResponse(
        p.getPublicId(),
        p.getCode(),
        p.getName(),
        p.getDescription(),
        p.getLoanType().name(),
        p.getPricingModel().name(),
        p.getRepaymentType().name(),
        p.getDefaultInstallmentCount(),
        p.getDefaultRatePercent(),
        p.getMaxInterestPercent(),
        p.getDefaultTermDays(),
        p.getCollectionDays() == null ? null : List.copyOf(p.collectionDaySet()),
        p.getGraceDays(),
        p.getMinPrincipal(),
        p.getMaxPrincipal(),
        p.getStatus().name(),
        p.getCreatedAt(),
        p.getUpdatedAt(),
        p.getVersion());
  }
}
