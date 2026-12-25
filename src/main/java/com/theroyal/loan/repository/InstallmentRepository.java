package com.theroyal.loan.repository;

import com.theroyal.loan.entity.Installment;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InstallmentRepository extends JpaRepository<Installment, Long> {

  List<Installment> findByLoanIdOrderByDueDateAscSeqAsc(Long loanId);

  List<Installment> findByLoanIdInOrderByDueDateAscSeqAsc(Collection<Long> loanIds);
}
