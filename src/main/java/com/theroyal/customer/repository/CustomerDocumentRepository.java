package com.theroyal.customer.repository;

import com.theroyal.customer.entity.CustomerDocument;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CustomerDocumentRepository extends JpaRepository<CustomerDocument, Long> {

  List<CustomerDocument> findByCustomerIdOrderByIdAsc(Long customerId);
}
