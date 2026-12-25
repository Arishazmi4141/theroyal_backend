package com.theroyal.employee.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.employee.service.EmployeePhotoService;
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

/** Employee photos (Q-26): admin uploads/removes; anyone signed in reads their own. */
@RestController
@RequestMapping("/api/v1")
public class EmployeePhotoController {

  private final EmployeePhotoService photos;
  private final ClientInfoResolver clientInfo;

  public EmployeePhotoController(EmployeePhotoService photos, ClientInfoResolver clientInfo) {
    this.photos = photos;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @PostMapping(path = "/employees/{id}/photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
  public ApiResponse<PhotoLink> upload(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @RequestPart("file") MultipartFile file,
      HttpServletRequest request) {
    return ApiResponse.ok(photos.upload(id, file, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @GetMapping("/employees/{id}/photo")
  public ApiResponse<PhotoLink> get(@PathVariable UUID id) {
    return ApiResponse.ok(photos.link(id));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @DeleteMapping("/employees/{id}/photo")
  public ResponseEntity<Void> remove(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    photos.remove(id, me, clientInfo.resolve(request));
    return ResponseEntity.noContent().build();
  }

  @PreAuthorize("hasAuthority('AUTH_SELF')")
  @GetMapping("/me/photo")
  public ApiResponse<PhotoLink> mine(@AuthenticationPrincipal AuthenticatedUser me) {
    return ApiResponse.ok(photos.mine(me));
  }
}
