package com.theroyal.accounting.repository;

import com.theroyal.accounting.entity.LedgerEntry;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntry, Long> {

  List<LedgerEntry> findByJournalIdInOrderByIdAsc(Collection<Long> journalIds);
}
