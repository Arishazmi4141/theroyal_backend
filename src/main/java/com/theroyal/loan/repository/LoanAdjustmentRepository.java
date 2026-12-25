package com.theroyal.loan.repository;

import com.theroyal.loan.entity.LoanAdjustment;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LoanAdjustmentRepository extends JpaRepository<LoanAdjustment, Long> {

  List<LoanAdjustment> findByLoanIdOrderByIdAsc(Long loanId);
}
