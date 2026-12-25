package com.theroyal.customer.dto;

import com.theroyal.customer.entity.Customer;
import java.util.UUID;

/**
 * What a collector sees about an assigned customer (docs/04 §4): contact details only. No notes, no
 * ID documents, no joining or audit data. [PROVISIONAL Q-20]
 */
public record AssignedCustomerResponse(
    UUID publicId,
    String customerRef,
    String fullName,
    String mobile,
    String altMobile,
    String address,
    String area,
    String city,
    String status,
    boolean hasPhoto) {

  public static AssignedCustomerResponse of(Customer c) {
    return new AssignedCustomerResponse(
        c.getPublicId(),
        c.getCustomerRef(),
        c.getFullName(),
        c.getMobile(),
        c.getAltMobile(),
        c.getAddress(),
        c.getArea(),
        c.getCity(),
        c.getStatus().name(),
        c.getPhotoKey() != null);
  }
}
