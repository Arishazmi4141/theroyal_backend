package com.theroyal.customer.dto;

import com.theroyal.customer.entity.CustomerDocument;
import java.time.Instant;
import java.util.UUID;

public record DocumentResponse(
    UUID publicId, String docType, String maskedNumber, Instant createdAt) {

  public static DocumentResponse of(CustomerDocument d) {
    return new DocumentResponse(
        d.getPublicId(), d.getDocType().name(), d.getMaskedNumber(), d.getCreatedAt());
  }
}
