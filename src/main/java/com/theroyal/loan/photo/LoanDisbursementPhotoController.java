package com.theroyal.loan.photo;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * A loan's disbursement photo (owner request 2026-12-22). Upload is {@code multipart/form-data}
 * with one part {@code file} (JPEG or PNG, at most 5 MB); the service checks the permission of the
 * loan's type. There is no delete: a wrong picture is replaced.
 */
@RestController
@RequestMapping("/api/v1/loans/{loanNumber}/disbursement-photo")
public class LoanDisbursementPhotoController {

  private final LoanDisbursementPhotoService photos;
  private final ClientInfoResolver clientInfo;

  public LoanDisbursementPhotoController(
      LoanDisbursementPhotoService photos, ClientInfoResolver clientInfo) {
    this.photos = photos;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAnyAuthority('LOAN_DAILY_MANAGE', 'LOAN_WEEKLY_ALL', 'LOAN_MONTHLY_ALL')")
  @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<DisbursementPhotoResponse> upload(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestPart("file") MultipartFile file,
      HttpServletRequest request) {
    return ApiResponse.ok(photos.upload(loanNumber, file, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAnyAuthority('LOAN_DAILY_VIEW_ALL', 'LOAN_WEEKLY_ALL', 'LOAN_MONTHLY_ALL')")
  @GetMapping
  public ApiResponse<DisbursementPhotoResponse> get(
      @AuthenticationPrincipal AuthenticatedUser me, @PathVariable String loanNumber) {
    return ApiResponse.ok(photos.get(loanNumber, me));
  }
}
