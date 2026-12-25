package com.theroyal.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.Role;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The seeded permission data matches the code and docs/04 §2. */
class PermissionCatalogueIT extends IntegrationTest {

  static final List<String> EMPLOYEE_PERMISSIONS =
      List.of(
          "AUTH_SELF",
          "CASH_SELF_VIEW",
          "COLLECTION_RECORD_ASSIGNED",
          "COLLECTION_REVERSAL_REQUEST",
          "COLLECTION_VIEW_OWN",
          "CUSTOMER_VIEW_ASSIGNED",
          "DASHBOARD_SELF_VIEW",
          "LOAN_DAILY_VIEW_ASSIGNED",
          "NOTIFICATION_SELF",
          "RECEIPT_PRINT",
          "REPORT_EXPORT",
          "REPORT_SELF_VIEW",
          "TOPUP_REQUEST");

  static List<String> constants() {
    return Arrays.stream(Permissions.class.getDeclaredFields())
        .filter(f -> Modifier.isStatic(f.getModifiers()) && f.getType() == String.class)
        .map(PermissionCatalogueIT::value)
        .sorted()
        .toList();
  }

  static String value(Field field) {
    try {
      return (String) field.get(null);
    } catch (IllegalAccessException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void databaseAndCodeListTheSamePermissions() {
    List<String> inDatabase =
        jdbc.queryForList("SELECT code FROM permissions ORDER BY code", String.class);
    assertThat(inDatabase).isEqualTo(constants());
  }

  @Test
  void adminHasEveryPermission() {
    long adminId = roles.findByCode(Role.ADMIN).orElseThrow().getId();
    assertThat(roles.findPermissionCodes(adminId)).isEqualTo(constants());
  }

  @Test
  void employeeHasOnlySelfAndAssignedScopePermissions() {
    long employeeId = roles.findByCode(Role.EMPLOYEE).orElseThrow().getId();
    assertThat(roles.findPermissionCodes(employeeId)).isEqualTo(EMPLOYEE_PERMISSIONS);
  }
}
