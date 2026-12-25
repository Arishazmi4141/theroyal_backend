package com.theroyal.loan.photo;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.service.LoanPermissions;
import com.theroyal.photo.PhotoService;
import com.theroyal.photo.dto.PhotoLink;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * The disbursement photo of a loan (owner request 2026-12-22): proof that the money was handed
 * over, taken with the camera or picked from the gallery (e.g. a UPI screenshot). Added or replaced
 * by whoever manages the loan's type; read by whoever views that type in full; never removed. It is
 * evidence only: nothing financial depends on it.
 */
@Service
public class LoanDisbursementPhotoService {

  private final LoanAccountRepository loans;
  private final LoanDisbursementPhotoRepository rows;
  private final PhotoService photos;
  private final AuditService audit;
  private final Clock clock;

  public LoanDisbursementPhotoService(
      LoanAccountRepository loans,
      LoanDisbursementPhotoRepository rows,
      PhotoService photos,
      AuditService audit,
      Clock clock) {
    this.loans = loans;
    this.rows = rows;
    this.photos = photos;
    this.audit = audit;
    this.clock = clock;
  }

  @Transactional
  public DisbursementPhotoResponse upload(
      String loanNumber, MultipartFile file, AuthenticatedUser me, ClientInfo client) {
    LoanAccount loan = load(loanNumber);
    LoanPermissions.requireManage(loan, me);
    byte[] bytes = photos.read(file);
    LoanDisbursementPhoto row = rows.findForUpdate(loan.getId()).orElse(null);
    String replaced = row == null ? null : row.getPhotoKey();
    PhotoService.Stored stored =
        photos.store(PhotoService.Owner.LOAN_DISBURSEMENT, loan.getPublicId(), bytes, replaced);
    Instant now = clock.instant();
    if (row == null) {
      row = rows.save(LoanDisbursementPhoto.create(loan.getId(), stored.key(), me.userId(), now));
    } else {
      row.replace(stored.key(), me.userId(), now);
    }
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("width", stored.width());
    after.put("height", stored.height());
    after.put("bytes", stored.bytes());
    after.put("replacedEarlierPhoto", replaced != null);
    audit.record(
        AuditEntry.of(AuditAction.LOAN_DISBURSEMENT_PHOTO_UPDATED)
            .actor(me.userId(), me.role())
            .entity("LOAN", loan.getLoanNumber())
            .after(after)
            .client(client)
            .build());
    return response(photos.link(stored.key()), now);
  }

  @Transactional(readOnly = true)
  public DisbursementPhotoResponse get(String loanNumber, AuthenticatedUser me) {
    LoanAccount loan = load(loanNumber);
    if (!LoanPermissions.viewableTypes(me).contains(loan.getLoanType())) {
      throw new AccessDeniedException("Missing view permission for " + loan.getLoanType());
    }
    return rows.findById(loan.getId())
        .map(p -> response(photos.link(p.getPhotoKey()), p.getUploadedAt()))
        .orElseGet(DisbursementPhotoResponse::none);
  }

  private static DisbursementPhotoResponse response(PhotoLink link, Instant uploadedAt) {
    return new DisbursementPhotoResponse(true, link.url(), link.expiresAt(), uploadedAt);
  }

  private LoanAccount load(String loanNumber) {
    return loans.findByLoanNumber(loanNumber).orElseThrow(() -> new NotFoundException("Loan"));
  }
}
