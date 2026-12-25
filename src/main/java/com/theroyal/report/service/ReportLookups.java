package com.theroyal.report.service;

import com.theroyal.common.error.ValidationFailedException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/** Resolves the public ids a report filter receives. */
@Component
class ReportLookups {

  /** An employee named by a filter. */
  record EmployeeRef(long id, String code, String name) {

    String display() {
      return name + " (" + code + ")";
    }
  }

  private final NamedParameterJdbcTemplate jdbc;

  ReportLookups(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** The employee with this public id, or 400 on {@code employeeId}. */
  EmployeeRef employee(UUID publicId) {
    List<EmployeeRef> found =
        jdbc.query(
            "SELECT id, employee_code, full_name FROM employees WHERE public_id = :id",
            new MapSqlParameterSource("id", publicId),
            (rs, i) ->
                new EmployeeRef(
                    rs.getLong("id"), rs.getString("employee_code"), rs.getString("full_name")));
    if (found.isEmpty()) {
      throw ValidationFailedException.of("employeeId", "no such employee");
    }
    return found.getFirst();
  }

  String userName(long userId) {
    return jdbc.queryForObject(
        "SELECT full_name FROM users WHERE id = :id",
        new MapSqlParameterSource("id", userId),
        String.class);
  }
}
