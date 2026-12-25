package com.theroyal.loan.photo;

import java.time.Instant;

/**
 * A loan's disbursement photo: {@code present} false when none was added (then every other field is
 * null); otherwise a signed URL valid for a few minutes and when it was added.
 */
public record DisbursementPhotoResponse(
    boolean present, String url, Instant expiresAt, Instant uploadedAt) {

  static DisbursementPhotoResponse none() {
    return new DisbursementPhotoResponse(false, null, null, null);
  }
}
