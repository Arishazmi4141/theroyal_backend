package com.theroyal.customer.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

/**
 * An ID document reference. Only the last four characters are ever stored (DPDP Act; Aadhaar
 * numbers in full are never kept): the API accepts nothing longer.
 */
@Entity
@Table(name = "customer_documents")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CustomerDocument {

  public static final Pattern LAST_FOUR = Pattern.compile("[A-Z0-9]{4}");

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, unique = true, updatable = false)
  private UUID publicId;

  @Column(name = "customer_id", nullable = false, updatable = false)
  private Long customerId;

  @Enumerated(EnumType.STRING)
  @Column(name = "doc_type", nullable = false, length = 30, updatable = false)
  private DocumentType docType;

  @Column(name = "masked_number", nullable = false, length = 30, updatable = false)
  private String maskedNumber;

  @Column(name = "file_key", length = 200)
  private String fileKey;

  @Column(name = "verified_by")
  private Long verifiedBy;

  @Column(name = "verified_at")
  private Instant verifiedAt;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "created_by", updatable = false)
  private Long createdBy;

  /**
   * @param lastFour exactly 4 letters/digits (upper-cased here)
   */
  public static CustomerDocument create(
      Long customerId, DocumentType type, String lastFour, Long actorId) {
    String four = lastFour.strip().toUpperCase(Locale.ROOT);
    if (!LAST_FOUR.matcher(four).matches()) {
      throw new IllegalArgumentException("lastFour must be 4 letters or digits");
    }
    CustomerDocument doc = new CustomerDocument();
    doc.publicId = UUID.randomUUID();
    doc.customerId = customerId;
    doc.docType = type;
    doc.maskedNumber = mask(type, four);
    doc.createdBy = actorId;
    return doc;
  }

  /** AADHAAR → XXXX-XXXX-1234; others → XXXX1234. */
  static String mask(DocumentType type, String lastFour) {
    return type == DocumentType.AADHAAR ? "XXXX-XXXX-" + lastFour : "XXXX" + lastFour;
  }
}
