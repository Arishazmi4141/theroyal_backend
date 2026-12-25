package com.theroyal.loan.repository;

import com.theroyal.loan.calculation.Schedule;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Inserts a schedule's installments in one JDBC batch (a daily loan has ~120 rows; one round trip
 * instead of one per row with IDENTITY keys).
 */
@Repository
public class InstallmentWriter {

  private final JdbcTemplate jdbc;

  public InstallmentWriter(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void insert(long loanId, long scheduleVersionId, List<Schedule.Line> lines) {
    jdbc.batchUpdate(
        "INSERT INTO loan_installments (loan_id, schedule_version_id, seq, due_date, expected_amount)"
            + " VALUES (?, ?, ?, ?, ?)",
        lines,
        200,
        (ps, line) -> {
          ps.setLong(1, loanId);
          ps.setLong(2, scheduleVersionId);
          ps.setInt(3, line.seq());
          ps.setObject(4, line.dueDate());
          ps.setBigDecimal(5, line.amount());
        });
  }
}
