package com.theroyal.photo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.photo.dto.PhotoLink;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Objects follow the transaction: replaced ones go after a commit, new ones after a rollback. */
class PhotoServiceTest {

  static class FakeStorage implements PhotoStorage {
    final Map<String, byte[]> objects = new HashMap<>();
    boolean on = true;

    @Override
    public boolean enabled() {
      return on;
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
      objects.put(key, bytes);
    }

    @Override
    public void delete(String key) {
      objects.remove(key);
    }

    @Override
    public PhotoLink link(String key) {
      return new PhotoLink("https://x/" + key, Instant.now());
    }
  }

  final FakeStorage storage = new FakeStorage();
  final PhotoService photos = new PhotoService(storage);
  byte[] png;

  @BeforeEach
  void begin() throws Exception {
    TransactionSynchronizationManager.initSynchronization();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB), "png", out);
    png = out.toByteArray();
  }

  @AfterEach
  void end() {
    TransactionSynchronizationManager.clearSynchronization();
  }

  void finish(int status) {
    for (TransactionSynchronization s : TransactionSynchronizationManager.getSynchronizations()) {
      if (status == TransactionSynchronization.STATUS_COMMITTED) {
        s.afterCommit();
      }
      s.afterCompletion(status);
    }
    TransactionSynchronizationManager.clearSynchronization();
    TransactionSynchronizationManager.initSynchronization();
  }

  @Test
  void aCommitDeletesTheReplacedPhotoAndARollbackTheNewOne() {
    UUID owner = UUID.randomUUID();
    storage.objects.put("customers/" + owner + "/old.jpg", new byte[] {1});
    PhotoService.Stored first =
        photos.store(PhotoService.Owner.CUSTOMER, owner, png, "customers/" + owner + "/old.jpg");
    assertThat(first.key()).matches("customers/" + owner + "/[0-9a-f-]{36}\\.jpg");
    assertThat(first.width()).isEqualTo(40);
    assertThat(storage.objects).containsKeys(first.key(), "customers/" + owner + "/old.jpg");
    finish(TransactionSynchronization.STATUS_COMMITTED);
    assertThat(storage.objects).containsOnlyKeys(first.key());

    PhotoService.Stored second = photos.store(PhotoService.Owner.EMPLOYEE, owner, png, first.key());
    assertThat(second.key()).startsWith("employees/" + owner + "/");
    finish(TransactionSynchronization.STATUS_ROLLED_BACK);
    assertThat(storage.objects).containsOnlyKeys(first.key());

    photos.discard(first.key());
    finish(TransactionSynchronization.STATUS_ROLLED_BACK);
    assertThat(storage.objects).containsOnlyKeys(first.key());
    photos.discard(first.key());
    finish(TransactionSynchronization.STATUS_COMMITTED);
    assertThat(storage.objects).isEmpty();
  }

  @Test
  void withoutStorageNothingIsProcessed() {
    storage.on = false;
    assertThatThrownBy(() -> photos.read(new MockMultipartFile("file", png)))
        .isInstanceOf(PhotoStorageUnavailableException.class);
    storage.on = true;
    assertThatThrownBy(() -> photos.read(new MockMultipartFile("file", new byte[0])))
        .isInstanceOf(com.theroyal.common.error.ValidationFailedException.class);
    assertThat(photos.read(new MockMultipartFile("file", png))).isEqualTo(png);
  }
}
