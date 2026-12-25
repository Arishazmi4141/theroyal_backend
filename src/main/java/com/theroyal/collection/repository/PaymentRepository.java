package com.theroyal.collection.repository;

import com.theroyal.collection.entity.Payment;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository
    extends JpaRepository<Payment, Long>, JpaSpecificationExecutor<Payment> {

  Optional<Payment> findByReceiptNumber(String receiptNumber);

  @Query("select p.loanId from Payment p where p.receiptNumber = :receipt")
  Optional<Long> findLoanIdByReceiptNumber(@Param("receipt") String receiptNumber);

  @Query("select p.loanId from Payment p where p.id = :id")
  Optional<Long> findLoanIdById(@Param("id") Long id);

  List<Payment> findByLoanIdOrderByPostedAtDescIdDesc(Long loanId);

  List<Payment> findByLoanIdInAndPaymentDateAndStatus(
      List<Long> loanIds, LocalDate paymentDate, com.theroyal.collection.entity.PaymentStatus s);

  /** The latest payment date of the loan's posted payments, other than {@code excludedId}. */
  @Query(
      "select max(p.paymentDate) from Payment p where p.loanId = :loanId"
          + " and p.status = com.theroyal.collection.entity.PaymentStatus.POSTED"
          + " and p.id <> :excludedId")
  Optional<LocalDate> lastPostedPaymentDate(
      @Param("loanId") Long loanId, @Param("excludedId") Long excludedId);
}
