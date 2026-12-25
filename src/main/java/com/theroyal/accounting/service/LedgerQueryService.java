package com.theroyal.accounting.service;

import com.theroyal.accounting.dto.JournalResponse;
import com.theroyal.accounting.dto.LedgerAccountResponse;
import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.entity.LedgerAccount;
import com.theroyal.accounting.entity.LedgerEntry;
import com.theroyal.accounting.entity.LedgerJournal;
import com.theroyal.accounting.repository.LedgerAccountRepository;
import com.theroyal.accounting.repository.LedgerEntryRepository;
import com.theroyal.accounting.repository.LedgerJournalRepository;
import com.theroyal.common.error.NotFoundException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read side of the ledger (A-23/A-10 ledger tab). */
@Service
public class LedgerQueryService {

  /** Journal filters; {@code loanId} is the internal id resolved from a loan number. */
  public record Filter(Long loanId, JournalType type, LocalDate from, LocalDate to) {}

  private final LedgerAccountRepository accounts;
  private final LedgerJournalRepository journals;
  private final LedgerEntryRepository entries;
  private final JdbcTemplate jdbc;

  public LedgerQueryService(
      LedgerAccountRepository accounts,
      LedgerJournalRepository journals,
      LedgerEntryRepository entries,
      JdbcTemplate jdbc) {
    this.accounts = accounts;
    this.journals = journals;
    this.entries = entries;
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public List<LedgerAccountResponse> accounts() {
    Map<Long, BigDecimal[]> totals = new HashMap<>();
    jdbc.query(
        "SELECT account_id, sum(debit) AS d, sum(credit) AS c FROM ledger_entries GROUP BY account_id",
        rs -> {
          totals.put(
              rs.getLong("account_id"),
              new BigDecimal[] {rs.getBigDecimal("d"), rs.getBigDecimal("c")});
        });
    List<LedgerAccount> all = accounts.findAllByOrderByCodeAsc();
    Map<String, BigDecimal[]> byCode = new LinkedHashMap<>();
    for (LedgerAccount a : all) {
      BigDecimal[] t = totals.getOrDefault(a.getId(), new BigDecimal[] {zero(), zero()});
      byCode.put(a.getCode(), new BigDecimal[] {t[0], t[1]});
    }
    for (LedgerAccount a : all) {
      if (a.getParentCode() != null && byCode.containsKey(a.getParentCode())) {
        BigDecimal[] parent = byCode.get(a.getParentCode());
        BigDecimal[] child = byCode.get(a.getCode());
        parent[0] = parent[0].add(child[0]);
        parent[1] = parent[1].add(child[1]);
      }
    }
    List<LedgerAccountResponse> result = new ArrayList<>();
    for (LedgerAccount a : all) {
      BigDecimal[] t = byCode.get(a.getCode());
      boolean debitNormal = "ASSET".equals(a.getType()) || "EXPENSE".equals(a.getType());
      BigDecimal balance = debitNormal ? t[0].subtract(t[1]) : t[1].subtract(t[0]);
      result.add(
          new LedgerAccountResponse(
              a.getCode(),
              a.getName(),
              a.getType(),
              a.getParentCode(),
              a.isHeader(),
              t[0],
              t[1],
              balance));
    }
    return result;
  }

  /** {@code loanNumbers} maps internal loan ids to loan numbers for the page. */
  @Transactional(readOnly = true)
  public Page<JournalResponse> journals(
      Filter f, Pageable pageable, Function<Collection<Long>, Map<Long, String>> loanNumbers) {
    Specification<LedgerJournal> spec = (root, query, cb) -> cb.conjunction();
    if (f.loanId() != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("loanId"), f.loanId()));
    }
    if (f.type() != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("txnType"), f.type()));
    }
    if (f.from() != null) {
      spec = spec.and((root, query, cb) -> cb.greaterThanOrEqualTo(root.get("txnDate"), f.from()));
    }
    if (f.to() != null) {
      spec = spec.and((root, query, cb) -> cb.lessThanOrEqualTo(root.get("txnDate"), f.to()));
    }
    Page<LedgerJournal> page = journals.findAll(spec, pageable);
    return toResponses(page, loanNumbers);
  }

  @Transactional(readOnly = true)
  public JournalResponse journal(
      String journalNo, Function<Collection<Long>, Map<Long, String>> loanNumbers) {
    LedgerJournal j =
        journals.findByJournalNo(journalNo).orElseThrow(() -> new NotFoundException("Journal"));
    return toResponses(new org.springframework.data.domain.PageImpl<>(List.of(j)), loanNumbers)
        .getContent()
        .get(0);
  }

  private Page<JournalResponse> toResponses(
      Page<LedgerJournal> page, Function<Collection<Long>, Map<Long, String>> loanNumbers) {
    List<Long> ids = page.getContent().stream().map(LedgerJournal::getId).toList();
    Map<Long, List<LedgerEntry>> lines =
        ids.isEmpty()
            ? Map.of()
            : entries.findByJournalIdInOrderByIdAsc(ids).stream()
                .collect(Collectors.groupingBy(LedgerEntry::getJournalId));
    Map<Long, LedgerAccount> accountById =
        accounts.findAll().stream()
            .collect(Collectors.toMap(LedgerAccount::getId, Function.identity()));
    Map<Long, String> numbers =
        loanNumbers.apply(
            page.getContent().stream()
                .map(LedgerJournal::getLoanId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet()));
    Map<Long, String> reversed = new HashMap<>();
    page.getContent().stream()
        .map(LedgerJournal::getReversalOfJournalId)
        .filter(java.util.Objects::nonNull)
        .forEach(id -> journals.findById(id).ifPresent(j -> reversed.put(id, j.getJournalNo())));
    return page.map(j ->
        new JournalResponse(
            j.getJournalNo(),
            j.getTxnType().name(),
            j.getTxnDate(),
            j.getPostedAt(),
            j.getLoanId() == null ? null : numbers.get(j.getLoanId()),
            j.getReversalOfJournalId() == null ? null : reversed.get(j.getReversalOfJournalId()),
            j.getNarration(),
            lines.getOrDefault(j.getId(), List.of()).stream()
                .map(e -> {
                  LedgerAccount a = accountById.get(e.getAccountId());
                  return new JournalResponse.Line(
                      a.getCode(), a.getName(), e.getDebit(), e.getCredit());
                })
                .toList()));
  }

  private static BigDecimal zero() {
    return BigDecimal.ZERO.setScale(2);
  }
}
