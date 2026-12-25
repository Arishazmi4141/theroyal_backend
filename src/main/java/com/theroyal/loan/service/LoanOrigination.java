package com.theroyal.loan.service;

import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.Posting;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.numbering.NumberSequenceService;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.entity.Customer;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.Pricing;
import com.theroyal.loan.calculation.Schedule;
import com.theroyal.loan.calculation.TermsWarning;
import com.theroyal.loan.entity.DisbursementMethod;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.ScheduleVersion;
import com.theroyal.loan.repository.InstallmentWriter;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.repository.ScheduleVersionRepository;
import com.theroyal.loanproduct.entity.LoanProduct;
import com.theroyal.loanproduct.repository.LoanProductRepository;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * What every loan type shares when a loan is given (CLAUDE.md §5.3): the checks on customer,
 * product and dates, the warnings the admin must acknowledge, and the one-transaction opening: loan
 * number, contract, schedule version 1 with its installments, the disbursement journal, the balance
 * cache and the {@code LOAN_CREATED} audit entry. Type-specific pricing and due dates stay in the
 * daily, weekly and monthly services.
 */
@Component
public class LoanOrigination {

  /** How far back a disbursement may be entered (bringing existing loans into the system). */
  public static final int MAX_BACKDATE_DAYS = 3660;

  /**
   * Everything needed to open a loan; computed and validated by the type's service.
   *
   * @param extraTerms agreed terms that have no column on the loan (e.g. the months of a monthly
   *     rate), kept in the {@code LOAN_CREATED} audit entry
   * @param disbursementJournal false when the caller posts the disbursement itself (a carry-forward
   *     renewal posts one combined journal, spec §14)
   */
  public record Opening(
      Customer customer,
      LoanProduct product,
      LoanAccount.Contract contract,
      Schedule schedule,
      String notes,
      Collection<String> acknowledgedWarnings,
      Map<String, Object> extraTerms,
      boolean disbursementJournal) {

    public Opening(
        Customer customer,
        LoanProduct product,
        LoanAccount.Contract contract,
        Schedule schedule,
        String notes,
        Collection<String> acknowledgedWarnings,
        Map<String, Object> extraTerms) {
      this(customer, product, contract, schedule, notes, acknowledgedWarnings, extraTerms, true);
    }

    /** The same loan opened by a renewal of {@code oldLoanNumber}. */
    public Opening renewing(String oldLoanNumber, String mode, boolean postJournal) {
      Map<String, Object> extra = new LinkedHashMap<>(extraTerms == null ? Map.of() : extraTerms);
      extra.put("renewalOf", oldLoanNumber);
      extra.put("renewalMode", mode);
      return new Opening(
          customer, product, contract, schedule, notes, acknowledgedWarnings, extra, postJournal);
    }
  }

  /** The opened loan and its disbursement journal number (null when the caller posts it). */
  public record Opened(LoanAccount loan, String journalNo) {}

  private final LoanProductRepository products;
  private final LoanAccountRepository loans;
  private final ScheduleVersionRepository versions;
  private final InstallmentWriter installmentWriter;
  private final LoanQueryService queries;
  private final LedgerPostingService ledger;
  private final NumberSequenceService numbers;
  private final AuditService audit;
  private final BusinessTime time;

  public LoanOrigination(
      LoanProductRepository products,
      LoanAccountRepository loans,
      ScheduleVersionRepository versions,
      InstallmentWriter installmentWriter,
      LoanQueryService queries,
      LedgerPostingService ledger,
      NumberSequenceService numbers,
      AuditService audit,
      BusinessTime time) {
    this.products = products;
    this.loans = loans;
    this.versions = versions;
    this.installmentWriter = installmentWriter;
    this.queries = queries;
    this.ledger = ledger;
    this.numbers = numbers;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ checks

  public static void requireActive(Customer customer) {
    if (!customer.isActive()) {
      throw new BusinessRuleException(
          "CUSTOMER_NOT_ACTIVE", "Loans can only be given to active customers");
    }
  }

  /** The product by code (case-insensitive); it must be ACTIVE and of the loan's type. */
  @Transactional(readOnly = true)
  public LoanProduct product(String code, LoanType type) {
    if (code == null || code.isBlank()) {
      return null;
    }
    LoanProduct p =
        products
            .findByCode(code.strip().toUpperCase(Locale.ROOT))
            .orElseThrow(() -> ValidationFailedException.of("productCode", "unknown product"));
    if (p.getLoanType() != type) {
      throw ValidationFailedException.of(
          "productCode", "is not a " + type.name().toLowerCase(Locale.ROOT) + " loan product");
    }
    if (!p.isActive()) {
      throw ValidationFailedException.of("productCode", "is inactive");
    }
    return p;
  }

  /**
   * Disbursement date: today by default, never in the future, at most ~10 years back. A renewal
   * disburses today only: it settles the old loan as of today.
   */
  public LocalDate disbursementDate(
      LocalDate requested, List<FieldDetail> errors, boolean renewal) {
    LocalDate today = time.today();
    LocalDate d = requested != null ? requested : today;
    if (renewal && !d.equals(today)) {
      errors.add(new FieldDetail("disbursementDate", "must be today for a renewal"));
    } else if (d.isAfter(today)) {
      errors.add(new FieldDetail("disbursementDate", "cannot be in the future"));
    } else if (d.isBefore(today.minusDays(MAX_BACKDATE_DAYS))) {
      errors.add(new FieldDetail("disbursementDate", "is too far in the past"));
    }
    return d;
  }

  /** The product's principal limits and interest cap (D-52), reported on the given field. */
  public static void checkProductLimits(LoanProduct p, Pricing pricing, String valueField) {
    if (p == null) {
      return;
    }
    List<FieldDetail> errors = new ArrayList<>();
    if (p.getMinPrincipal() != null && pricing.principal().compareTo(p.getMinPrincipal()) < 0) {
      errors.add(
          new FieldDetail(
              "principal",
              "is below the product minimum of ₹" + p.getMinPrincipal().toPlainString()));
    }
    if (p.getMaxPrincipal() != null && pricing.principal().compareTo(p.getMaxPrincipal()) > 0) {
      errors.add(
          new FieldDetail(
              "principal",
              "is above the product maximum of ₹" + p.getMaxPrincipal().toPlainString()));
    }
    if (p.getMaxInterestPercent() != null
        && pricing.interestPercent().compareTo(p.getMaxInterestPercent()) > 0) {
      errors.add(
          new FieldDetail(
              valueField,
              "gives "
                  + pricing.interestPercent().stripTrailingZeros().toPlainString()
                  + "% interest, above the product cap of "
                  + p.getMaxInterestPercent().stripTrailingZeros().toPlainString()
                  + "%"));
    }
    if (!errors.isEmpty()) {
      throw new ValidationFailedException(errors);
    }
  }

  /**
   * The warnings shared by every loan type, in display order: zero interest, paise in the
   * installment, back-dated disbursement, other active loans and their arrears.
   *
   * @param installmentNoun how the regular installment is called, e.g. "daily amount"
   * @param renewedLoanId the loan a renewal replaces (left out of the customer's other loans)
   */
  @Transactional(readOnly = true)
  public Map<String, String> commonWarnings(
      Pricing pricing,
      LocalDate disbursementDate,
      Long customerId,
      String installmentNoun,
      Long renewedLoanId) {
    LocalDate today = time.today();
    Map<String, String> warnings = new LinkedHashMap<>();
    if (pricing.warnings().contains(TermsWarning.ZERO_INTEREST)) {
      warnings.put("ZERO_INTEREST", "Total payable equals the principal: this loan earns nothing.");
    }
    if (pricing.warnings().contains(TermsWarning.INSTALLMENT_HAS_PAISE)) {
      warnings.put(
          "INSTALLMENT_HAS_PAISE",
          "The "
              + installmentNoun
              + " "
              + Rupees.format(pricing.installmentAmount())
              + " has paise.");
    }
    if (disbursementDate.isBefore(today)) {
      warnings.put(
          "BACKDATED_DISBURSEMENT",
          "The disbursement date is in the past; installments before today will show as missed"
              + " until their collections are recorded.");
    }
    Map<LoanAccount, LoanPosition> active =
        new LinkedHashMap<>(queries.activeLoansOf(customerId, today));
    active.keySet().removeIf(l -> l.getId().equals(renewedLoanId));
    if (!active.isEmpty()) {
      warnings.put(
          "CUSTOMER_HAS_ACTIVE_LOAN",
          "The customer already has "
              + active.size()
              + " active loan(s): "
              + active.keySet().stream()
                  .map(LoanAccount::getLoanNumber)
                  .sorted()
                  .collect(Collectors.joining(", "))
              + ".");
      List<String> overdue =
          active.entrySet().stream()
              .filter(e -> e.getValue().arrears().signum() > 0)
              .map(e -> e.getKey().getLoanNumber())
              .sorted()
              .toList();
      if (!overdue.isEmpty()) {
        warnings.put(
            "CUSTOMER_HAS_ARREARS", "Unpaid installments on: " + String.join(", ", overdue) + ".");
      }
    }
    return warnings;
  }

  /** D-57: creation is refused while any current warning is not acknowledged. */
  public static void requireAcknowledged(
      Map<String, String> warnings, Collection<String> acknowledged) {
    Collection<String> given = acknowledged == null ? List.of() : acknowledged;
    List<String> missing =
        warnings.keySet().stream().filter(code -> !given.contains(code)).toList();
    if (!missing.isEmpty()) {
      throw new BusinessRuleException(
          "WARNINGS_NOT_ACKNOWLEDGED",
          "Review and acknowledge these warnings first: " + String.join(", ", missing));
    }
  }

  /**
   * Disbursement comes from business cash or the bank (employee cash-in-hand is for collections).
   */
  public static String cashAccount(DisbursementMethod method) {
    return method == DisbursementMethod.CASH ? AccountCodes.CASH_BUSINESS : AccountCodes.BANK_UPI;
  }

  // ------------------------------------------------------------------ opening

  /**
   * Opens the loan in the caller's transaction: number, contract, schedule version 1 (ORIGINAL),
   * installments, disbursement journal (Dr 1200 / Cr cash or bank, dated the disbursement date),
   * balance cache and audit. The acknowledged warnings are recorded in the audit entry.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Opened open(Opening o, AuthenticatedUser actor, ClientInfo client) {
    LocalDate today = time.today();
    LoanAccount.Contract c = o.contract();
    LoanAccount loan =
        loans.saveAndFlush(
            LoanAccount.open(
                numbers.nextInPeriod(sequence(c.loanType()), Integer.toString(today.getYear())),
                o.customer().getId(),
                o.product() == null ? null : o.product().getId(),
                c,
                o.notes(),
                today,
                actor.userId()));
    ScheduleVersion version =
        versions.saveAndFlush(
            new ScheduleVersion(
                loan.getId(),
                1,
                ScheduleVersion.Reason.ORIGINAL,
                c.disbursementDate(),
                c.installmentAmount(),
                c.installmentCount(),
                c.totalPayable(),
                null,
                actor.userId()));
    installmentWriter.insert(loan.getId(), version.getId(), o.schedule().lines());

    String journalNo = null;
    if (o.disbursementJournal()) {
      journalNo =
          ledger
              .post(
                  Posting.builder(
                          JournalType.DISBURSEMENT,
                          c.disbursementDate(),
                          "Disbursement "
                              + loan.getLoanNumber()
                              + " to "
                              + o.customer().getCustomerRef())
                      .loan(loan.getId())
                      .actor(actor.userId())
                      .debit(AccountCodes.LOANS_RECEIVABLE, loan.getId(), c.principal())
                      .credit(cashAccount(c.disbursementMethod()), null, c.principal())
                      .build())
              .journalNo();
    }

    loan.cachePosition(queries.position(loan, today));
    loans.flush();

    Map<String, Object> after = loan.snapshot();
    after.put("customerRef", o.customer().getCustomerRef());
    after.put("productCode", o.product() == null ? null : o.product().getCode());
    after.put("journalNo", journalNo);
    after.put(
        "acknowledgedWarnings",
        o.acknowledgedWarnings() == null ? List.of() : List.copyOf(o.acknowledgedWarnings()));
    if (o.extraTerms() != null) {
      after.putAll(o.extraTerms());
    }
    audit.record(
        AuditEntry.of(AuditAction.LOAN_CREATED)
            .actor(actor.userId(), actor.role())
            .entity("LOAN", loan.getLoanNumber())
            .after(after)
            .client(client)
            .build());
    return new Opened(loan, journalNo);
  }

  private static String sequence(LoanType type) {
    return switch (type) {
      case DAILY -> NumberSequenceService.LOAN_DAILY;
      case WEEKLY -> NumberSequenceService.LOAN_WEEKLY;
      case MONTHLY -> NumberSequenceService.LOAN_MONTHLY;
    };
  }
}
