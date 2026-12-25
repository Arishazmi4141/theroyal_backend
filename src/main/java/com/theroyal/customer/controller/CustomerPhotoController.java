package com.theroyal.customer.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.customer.service.CustomerPhotoService;
import com.theroyal.photo.dto.PhotoLink;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Customer photos (Q-26). Upload is {@code multipart/form-data} with one part {@code file} (JPEG or
 * PNG, at most 5 MB); every read returns a signed URL valid for a few minutes, never the image.
 */
@RestController
@RequestMapping("/api/v1")
public class CustomerPhotoController {

  private final CustomerPhotoService photos;
  private final ClientInfoResolver clientInfo;

  public CustomerPhotoController(CustomerPhotoService photos, ClientInfoResolver clientInfo) {
    this.photos = photos;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
  @PostMapping(path = "/customers/{id}/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<PhotoLink> upload(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @RequestPart("file") MultipartFile file,
      HttpServletRequest request) {
    return ApiResponse.ok(photos.upload(id, file, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_VIEW_ALL')")
  @GetMapping("/customers/{id}/photo")
  public ApiResponse<PhotoLink> get(@PathVariable UUID id) {
    return ApiResponse.ok(photos.link(id));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
  @DeleteMapping("/customers/{id}/photo")
  public ResponseEntity<Void> remove(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    photos.remove(id, me, clientInfo.resolve(request));
    return ResponseEntity.noContent().build();
  }

  /** The nominee's Aadhaar photo (owner request 2026-12-22): admins with document access only. */
  @PreAuthorize("hasAuthority('CUSTOMER_MANAGE') and hasAuthority('CUSTOMER_DOCUMENT_VIEW')")
  @PostMapping(
      path = "/customers/{id}/nominee-id-photo",
      consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<PhotoLink> uploadNomineeId(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @RequestPart("file") MultipartFile file,
      HttpServletRequest request) {
    return ApiResponse.ok(photos.uploadNomineeId(id, file, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_DOCUMENT_VIEW')")
  @GetMapping("/customers/{id}/nominee-id-photo")
  public ApiResponse<PhotoLink> nomineeId(@PathVariable UUID id) {
    return ApiResponse.ok(photos.nomineeIdLink(id));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_MANAGE') and hasAuthority('CUSTOMER_DOCUMENT_VIEW')")
  @DeleteMapping("/customers/{id}/nominee-id-photo")
  public ResponseEntity<Void> removeNomineeId(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    photos.removeNomineeId(id, me, clientInfo.resolve(request));
    return ResponseEntity.noContent().build();
  }

  /** An assigned customer's photo for their collector (Q-20); others answer 404. */
  @PreAuthorize("hasAuthority('CUSTOMER_VIEW_ASSIGNED')")
  @GetMapping("/me/customers/{id}/photo")
  public ApiResponse<PhotoLink> assigned(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ApiResponse.ok(photos.linkAssigned(me, id, clientInfo.resolve(request)));
  }
}
