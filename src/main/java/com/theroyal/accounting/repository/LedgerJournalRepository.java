package com.theroyal.accounting.repository;

import com.theroyal.accounting.entity.LedgerJournal;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface LedgerJournalRepository
    extends JpaRepository<LedgerJournal, Long>, JpaSpecificationExecutor<LedgerJournal> {

  Optional<LedgerJournal> findByJournalNo(String journalNo);
}
