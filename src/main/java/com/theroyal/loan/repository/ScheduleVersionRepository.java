package com.theroyal.loan.repository;

import com.theroyal.loan.entity.ScheduleVersion;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ScheduleVersionRepository extends JpaRepository<ScheduleVersion, Long> {

  List<ScheduleVersion> findByLoanIdOrderByVersionNoAsc(Long loanId);

  List<ScheduleVersion> findByLoanIdIn(java.util.Collection<Long> loanIds);
}
