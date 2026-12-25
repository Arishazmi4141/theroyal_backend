package com.theroyal.photo;

import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.photo.dto.PhotoLink;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

/**
 * Stores and links photos (Q-26). The object is written before the database points at it, so a row
 * never references a missing photo; the photo it replaces is deleted only after the commit, and a
 * new object is deleted again if the transaction rolls back.
 */
@Service
public class PhotoService {

  private static final Logger log = LoggerFactory.getLogger(PhotoService.class);

  /**
   * What a photo belongs to: the folder of its key (whose next segment is the owner row's public
   * id) and the longer side it is stored at.
   */
  public enum Owner {
    CUSTOMER("customers", PhotoImages.MAX_SIDE),
    EMPLOYEE("employees", PhotoImages.MAX_SIDE),
    /** A customer's nominee's Aadhaar card (owner request 2026-12-22). */
    NOMINEE_ID("nominee-ids", PhotoImages.DOCUMENT_SIDE),
    /** Proof that a loan's money was handed over (owner request 2026-12-22). */
    LOAN_DISBURSEMENT("loans", PhotoImages.DOCUMENT_SIDE);

    private final String folder;
    private final int maxSide;

    Owner(String folder, int maxSide) {
      this.folder = folder;
      this.maxSide = maxSide;
    }
  }

  /** A stored photo. */
  public record Stored(String key, int width, int height, int bytes) {}

  private final PhotoStorage storage;

  public PhotoService(PhotoStorage storage) {
    this.storage = storage;
  }

  /** Reads an upload; 503 first when there is no storage, so nothing is processed in vain. */
  public byte[] read(MultipartFile file) {
    requireEnabled();
    if (file == null || file.isEmpty()) {
      throw ValidationFailedException.of("file", "is required");
    }
    if (file.getSize() > PhotoImages.MAX_BYTES) {
      throw ValidationFailedException.of(
          "file", "must be at most " + (PhotoImages.MAX_BYTES / (1024 * 1024)) + " MB");
    }
    try {
      return file.getBytes();
    } catch (IOException e) {
      throw ValidationFailedException.of("file", "could not be read");
    }
  }

  /**
   * Normalises and stores a photo for {@code ownerId}; {@code replaced} (may be null) is deleted
   * once the caller's transaction commits.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Stored store(Owner owner, UUID ownerId, byte[] upload, String replaced) {
    requireEnabled();
    PhotoImages.Processed photo = PhotoImages.normalise(upload, owner.maxSide);
    String key = owner.folder + "/" + ownerId + "/" + UUID.randomUUID() + ".jpg";
    storage.put(key, photo.jpeg(), "image/jpeg");
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCompletion(int status) {
            if (status == STATUS_COMMITTED) {
              deleteQuietly(replaced);
            } else {
              deleteQuietly(key);
            }
          }
        });
    return new Stored(key, photo.width(), photo.height(), photo.jpeg().length);
  }

  /** Deletes a photo once the caller's transaction commits. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void discard(String key) {
    requireEnabled();
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void afterCommit() {
            deleteQuietly(key);
          }
        });
  }

  public PhotoLink link(String key) {
    return storage.link(key);
  }

  private void requireEnabled() {
    if (!storage.enabled()) {
      throw PhotoStorageUnavailableException.notConfigured();
    }
  }

  private void deleteQuietly(String key) {
    if (key == null) {
      return;
    }
    try {
      storage.delete(key);
    } catch (RuntimeException e) {
      // An orphaned object is harmless (private, unreferenced) and can be removed later.
      log.warn("Photo object {} could not be deleted; it is unreferenced", key);
    }
  }
}
