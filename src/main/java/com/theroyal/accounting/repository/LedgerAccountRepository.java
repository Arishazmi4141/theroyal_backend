package com.theroyal.accounting.repository;

import com.theroyal.accounting.entity.LedgerAccount;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LedgerAccountRepository extends JpaRepository<LedgerAccount, Long> {

  List<LedgerAccount> findByCodeIn(Collection<String> codes);

  List<LedgerAccount> findAllByOrderByCodeAsc();
}
