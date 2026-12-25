package com.theroyal.customer.service;

import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.dto.CustomerSummary;
import com.theroyal.customer.dto.MissedInstallment;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.dashboard.service.LedgerFlows;
import com.theroyal.dashboard.service.LoanBook;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.service.LoanPermissions;
import com.theroyal.security.AuthenticatedUser;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The customer profile's figures (A-04): totals across the customer's loans and the missed
 * installments of all of them. Loans of a type the caller does not view in full are left out.
 */
@Service
public class CustomerProfileService {

  /** States of {@link MissedInstallment}; OPEN = DUE or OVERDUE. */
  public enum MissedState {
    OPEN,
    DUE,
    OVERDUE,
    CLEARED,
    RESCHEDULED,
    ENDED
  }

  /**
   * Installments due before today, while the loan was live, not paid in full by the due date. A
   * live installment or one superseded after it fell due (an arrear folded into a reschedule)
   * counts; one superseded before it fell due was never missed (D-113). On time = allocations of
   * receipts still posted, dated on or before the due date (spec §7.1).
   */
  private static final String MISSED =
      """
      WITH m AS (
          SELECT l.loan_number, l.loan_type, l.status AS loan_status, l.grace_days, i.seq,
                 i.due_date, i.settled_on,
                 i.expected_amount - i.waived_amount AS expected,
                 i.allocated_amount,
                 i.superseded_by_version_id IS NOT NULL AS superseded,
                 coalesce((SELECT sum(pa.amount)
                             FROM payment_allocations pa
                             JOIN payments pm ON pm.id = pa.payment_id
                            WHERE pa.installment_id = i.id AND pm.status = 'POSTED'
                              AND pm.payment_date <= i.due_date), 0) AS on_time
            FROM loan_installments i
            JOIN loan_accounts l ON l.id = i.loan_id
            LEFT JOIN loan_schedule_versions sv ON sv.id = i.superseded_by_version_id
           WHERE l.customer_id = :customer AND l.loan_type IN (:types)
             AND l.status NOT IN ('DRAFT', 'CANCELLED')
             AND i.due_date < :today AND {live}
             AND (i.superseded_by_version_id IS NULL OR i.due_date < sv.effective_date)),
      s AS (
          SELECT m.*,
                 CASE
                     WHEN superseded THEN 'RESCHEDULED'
                     WHEN allocated_amount >= expected THEN 'CLEARED'
                     WHEN loan_status <> 'ACTIVE' THEN 'ENDED'
                     WHEN due_date < CAST(:today AS date) - grace_days THEN 'OVERDUE'
                     ELSE 'DUE'
                 END AS state
            FROM m
           WHERE on_time < expected)
      """
          .replace("{live}", LoanBook.DUE_WHILE_LIVE);

  private final CustomerRepository customers;
  private final LedgerFlows flows;
  private final LoanBook book;
  private final NamedParameterJdbcTemplate jdbc;
  private final BusinessTime time;

  public CustomerProfileService(
      CustomerRepository customers,
      LedgerFlows flows,
      LoanBook book,
      NamedParameterJdbcTemplate jdbc,
      BusinessTime time) {
    this.customers = customers;
    this.flows = flows;
    this.book = book;
    this.jdbc = jdbc;
    this.time = time;
  }

  @Transactional(readOnly = true)
  public CustomerSummary summary(UUID customerId, AuthenticatedUser me) {
    Customer c = load(customerId);
    Set<LoanType> types = types(me);
    LocalDate today = time.today();
    LedgerFlows.Flows f = flows.customerTotal(c.getId(), types);
    LoanBook.Totals live = book.customerTotals(today, c.getId(), types);
    MapSqlParameterSource p = params(c.getId(), types, today);

    CustomerSummary.Loans loans =
        jdbc.queryForObject(
            """
            SELECT count(*) AS total,
                   count(*) FILTER (WHERE status = 'ACTIVE') AS active,
                   count(*) FILTER (WHERE status = 'CLOSED') AS closed,
                   count(*) FILTER (WHERE status = 'RENEWED') AS renewed,
                   count(*) FILTER (WHERE status = 'WRITTEN_OFF') AS written_off,
                   count(*) FILTER (WHERE status = 'CANCELLED') AS cancelled
              FROM loan_accounts
             WHERE customer_id = :customer AND loan_type IN (:types) AND status <> 'DRAFT'
            """,
            p,
            (rs, i) ->
                new CustomerSummary.Loans(
                    rs.getInt("total"),
                    rs.getInt("active"),
                    live.inArrears(),
                    live.pastMaturity(),
                    rs.getInt("closed"),
                    rs.getInt("renewed"),
                    rs.getInt("written_off"),
                    rs.getInt("cancelled")));

    CustomerSummary.Missed missed =
        jdbc.queryForObject(
            MISSED
                + """
                SELECT count(*) AS ever,
                       count(*) FILTER (WHERE state IN ('DUE', 'OVERDUE')) AS open,
                       coalesce(sum(expected - allocated_amount)
                                    FILTER (WHERE state IN ('DUE', 'OVERDUE')), 0) AS open_amount
                  FROM s
                """,
            p,
            (rs, i) ->
                new CustomerSummary.Missed(
                    rs.getInt("ever"), rs.getInt("open"), money(rs.getBigDecimal("open_amount"))));

    LocalDate lastPayment =
        jdbc.queryForObject(
            """
            SELECT max(pm.payment_date)
              FROM payments pm JOIN loan_accounts l ON l.id = pm.loan_id
             WHERE l.customer_id = :customer AND l.loan_type IN (:types)
               AND pm.status = 'POSTED' AND pm.method <> 'RENEWAL'
            """,
            p,
            LocalDate.class);

    return new CustomerSummary(
        c.getPublicId(),
        c.getCustomerRef(),
        c.getFullName(),
        c.getStatus().name(),
        types.stream().sorted().map(Enum::name).toList(),
        loans,
        f.lent(),
        f.disbursed(),
        f.received(),
        f.principal(),
        f.interest(),
        f.renewalInterest(),
        f.recoveries(),
        f.writeOffs(),
        live.receivables(),
        flows.customerReceivable(c.getId(), types),
        live.arrears(),
        live.overdue(),
        live.dueToday(),
        missed,
        lastPayment);
  }

  /** Missed installments of all the customer's loans, latest due first. */
  @Transactional(readOnly = true)
  public Page<MissedInstallment> missed(
      UUID customerId, MissedState state, Pageable pageable, AuthenticatedUser me) {
    Customer c = load(customerId);
    MapSqlParameterSource p = params(c.getId(), types(me), time.today());
    String where = "";
    if (state == MissedState.OPEN) {
      where = " WHERE state IN ('DUE', 'OVERDUE')";
    } else if (state != null) {
      where = " WHERE state = :state";
      p.addValue("state", state.name());
    }
    Long total = jdbc.queryForObject(MISSED + "SELECT count(*) FROM s" + where, p, Long.class);
    p.addValue("limit", pageable.getPageSize());
    p.addValue("offset", pageable.getOffset());
    List<MissedInstallment> rows =
        jdbc.query(
            MISSED
                + "SELECT * FROM s"
                + where
                + " ORDER BY due_date DESC, loan_number, seq LIMIT :limit OFFSET :offset",
            p,
            (rs, i) -> {
              BigDecimal expected = money(rs.getBigDecimal("expected"));
              BigDecimal allocated = money(rs.getBigDecimal("allocated_amount"));
              BigDecimal onTime = money(rs.getBigDecimal("on_time"));
              String st = rs.getString("state");
              boolean open = st.equals("DUE") || st.equals("OVERDUE");
              return new MissedInstallment(
                  rs.getString("loan_number"),
                  rs.getString("loan_type"),
                  rs.getInt("seq"),
                  rs.getObject("due_date", LocalDate.class),
                  onTime.signum() == 0 ? "MISSED" : "PARTIAL",
                  expected,
                  onTime,
                  allocated.subtract(onTime),
                  st.equals("CLEARED") ? rs.getObject("settled_on", LocalDate.class) : null,
                  st,
                  open ? expected.subtract(allocated) : money(null));
            });
    return new PageImpl<>(rows, pageable, total == null ? 0 : total);
  }

  /** Parses the {@code state} filter (any case); null when absent. */
  public static MissedState state(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return MissedState.valueOf(raw.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw ValidationFailedException.of(
          "state", "must be one of OPEN, DUE, OVERDUE, CLEARED, RESCHEDULED, ENDED");
    }
  }

  // ------------------------------------------------------------------ internals

  private Customer load(UUID id) {
    return customers.findByPublicId(id).orElseThrow(() -> new NotFoundException("Customer"));
  }

  private static Set<LoanType> types(AuthenticatedUser me) {
    Set<LoanType> types = LoanPermissions.viewableTypes(me);
    if (types.isEmpty()) {
      throw new AccessDeniedException("No loan type is viewable");
    }
    return types;
  }

  private static MapSqlParameterSource params(long customerId, Set<LoanType> types, LocalDate d) {
    return new MapSqlParameterSource("customer", customerId)
        .addValue("types", types.stream().map(Enum::name).toList())
        .addValue("today", d);
  }

  private static BigDecimal money(BigDecimal v) {
    return v == null ? BigDecimal.ZERO.setScale(2) : v.setScale(2);
  }
}
