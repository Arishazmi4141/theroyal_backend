package com.theroyal.customer.dto;

import com.theroyal.customer.entity.Customer;
import java.util.UUID;

public record CustomerBrief(
    UUID publicId, String customerRef, String fullName, String area, String city, String status) {

  public static CustomerBrief of(Customer c) {
    return new CustomerBrief(
        c.getPublicId(),
        c.getCustomerRef(),
        c.getFullName(),
        c.getArea(),
        c.getCity(),
        c.getStatus().name());
  }
}
