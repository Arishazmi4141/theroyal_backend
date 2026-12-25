package com.theroyal.accounting.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class CashAccountsTest {

  @Test
  void employeeCodeBecomesTheSubAccountSuffix() {
    assertThat(CashAccounts.suffix("TR-E-0003", 3)).isEqualTo("E0003");
    assertThat(CashAccounts.suffix("tr-e-0042", 42)).isEqualTo("E0042");
    // Anything unusual (too long, empty) falls back to the internal id, still a valid code.
    assertThat(CashAccounts.suffix("TR-E-0003-NORTH-ZONE-LONG", 7)).isEqualTo("E7");
    assertThat(CashAccounts.suffix("", 9)).isEqualTo("E9");
  }
}
