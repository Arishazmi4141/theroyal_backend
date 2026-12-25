package com.theroyal.customer.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.photo.PhotoService;
import com.theroyal.photo.dto.PhotoLink;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.ScopeDeniedException;
import com.theroyal.security.ScopeGuard;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Customer photos (A-03/A-04, E-04; Q-26): the admin uploads or removes; admins and the customer's
 * collector get a short-lived signed URL. The nominee's Aadhaar photo (owner request 2026-12-22) is
 * for admins with {@code CUSTOMER_DOCUMENT_VIEW} only, never for collectors (Q-20).
 */
@Service
public class CustomerPhotoService {

  private static final String ENTITY = "CUSTOMER";

  private final CustomerRepository customers;
  private final PhotoService photos;
  private final ScopeGuard scope;
  private final AuditService audit;

  public CustomerPhotoService(
      CustomerRepository customers, PhotoService photos, ScopeGuard scope, AuditService audit) {
    this.customers = customers;
    this.photos = photos;
    this.scope = scope;
    this.audit = audit;
  }

  @Transactional
  public PhotoLink upload(UUID id, MultipartFile file, AuthenticatedUser me, ClientInfo client) {
    byte[] bytes = photos.read(file);
    Customer customer = lock(id);
    String replaced = customer.getPhotoKey();
    PhotoService.Stored stored =
        photos.store(PhotoService.Owner.CUSTOMER, customer.getPublicId(), bytes, replaced);
    customer.changePhoto(stored.key(), me.userId());
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("width", stored.width());
    after.put("height", stored.height());
    after.put("bytes", stored.bytes());
    after.put("replacedEarlierPhoto", replaced != null);
    audit.record(
        AuditEntry.of(AuditAction.CUSTOMER_PHOTO_UPDATED)
            .actor(me.userId(), me.role())
            .entity(ENTITY, id.toString())
            .after(after)
            .client(client)
            .build());
    return photos.link(stored.key());
  }

  @Transactional
  public void remove(UUID id, AuthenticatedUser me, ClientInfo client) {
    Customer customer = lock(id);
    String key = customer.getPhotoKey();
    if (key == null) {
      throw new NotFoundException("Customer photo");
    }
    photos.discard(key);
    customer.changePhoto(null, me.userId());
    audit.record(
        AuditEntry.of(AuditAction.CUSTOMER_PHOTO_REMOVED)
            .actor(me.userId(), me.role())
            .entity(ENTITY, id.toString())
            .client(client)
            .build());
  }

  @Transactional(readOnly = true)
  public PhotoLink link(UUID id) {
    return linkOf(
        customers.findByPublicId(id).orElseThrow(() -> new NotFoundException("Customer")));
  }

  /** The collector's view: 404 (and a scope audit row) unless the customer is theirs. */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public PhotoLink linkAssigned(AuthenticatedUser me, UUID id, ClientInfo client) {
    return linkOf(scope.requireAssignedCustomer(me, id, client));
  }

  // ------------------------------------------------------------------ nominee's Aadhaar photo

  @Transactional
  public PhotoLink uploadNomineeId(
      UUID id, MultipartFile file, AuthenticatedUser me, ClientInfo client) {
    byte[] bytes = photos.read(file);
    Customer customer = lock(id);
    String replaced = customer.getNomineeIdPhotoKey();
    PhotoService.Stored stored =
        photos.store(PhotoService.Owner.NOMINEE_ID, customer.getPublicId(), bytes, replaced);
    customer.changeNomineeIdPhoto(stored.key(), me.userId());
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("width", stored.width());
    after.put("height", stored.height());
    after.put("bytes", stored.bytes());
    after.put("replacedEarlierPhoto", replaced != null);
    audit.record(
        AuditEntry.of(AuditAction.CUSTOMER_NOMINEE_ID_PHOTO_UPDATED)
            .actor(me.userId(), me.role())
            .entity(ENTITY, id.toString())
            .after(after)
            .client(client)
            .build());
    return photos.link(stored.key());
  }

  @Transactional
  public void removeNomineeId(UUID id, AuthenticatedUser me, ClientInfo client) {
    Customer customer = lock(id);
    String key = customer.getNomineeIdPhotoKey();
    if (key == null) {
      throw new NotFoundException("Nominee Aadhaar photo");
    }
    photos.discard(key);
    customer.changeNomineeIdPhoto(null, me.userId());
    audit.record(
        AuditEntry.of(AuditAction.CUSTOMER_NOMINEE_ID_PHOTO_REMOVED)
            .actor(me.userId(), me.role())
            .entity(ENTITY, id.toString())
            .client(client)
            .build());
  }

  @Transactional(readOnly = true)
  public PhotoLink nomineeIdLink(UUID id) {
    Customer customer =
        customers.findByPublicId(id).orElseThrow(() -> new NotFoundException("Customer"));
    if (customer.getNomineeIdPhotoKey() == null) {
      throw new NotFoundException("Nominee Aadhaar photo");
    }
    return photos.link(customer.getNomineeIdPhotoKey());
  }

  private PhotoLink linkOf(Customer customer) {
    if (customer.getPhotoKey() == null) {
      throw new NotFoundException("Customer photo");
    }
    return photos.link(customer.getPhotoKey());
  }

  private Customer lock(UUID id) {
    return customers
        .findByPublicIdForUpdate(id)
        .orElseThrow(() -> new NotFoundException("Customer"));
  }
}
