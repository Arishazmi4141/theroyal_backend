package com.theroyal.photo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.support.InMemoryPhotoStorage;
import com.theroyal.support.IntegrationTest;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Customer and employee photos (Q-26) through the API, with storage in memory: the image is
 * re-encoded, keys belong to their owner, reads are signed links, and collectors only see their own
 * customers' photos.
 */
class PhotoIT extends IntegrationTest {

  @Autowired InMemoryPhotoStorage storage;

  String admin;

  @BeforeEach
  void setUp() throws Exception {
    admin = adminToken();
  }

  static byte[] png(int w, int h) throws Exception {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setColor(Color.ORANGE);
    g.fillRect(0, 0, w, h);
    g.dispose();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(img, "png", out);
    return out.toByteArray();
  }

  ResultActions upload(String token, String path, byte[] bytes) throws Exception {
    return call(
        multipart(path)
            .file(new MockMultipartFile("file", "photo.png", "image/png", bytes))
            .with(bearer(token)));
  }

  String keyOf(String table, Object publicId) {
    return jdbc.queryForObject(
        "SELECT photo_key FROM " + table + " WHERE public_id = ?::uuid",
        String.class,
        publicId.toString());
  }

  @Test
  void customerPhotosAreStoredLinkedAndScoped() throws Exception {
    Employee collector = createEmployee();
    Employee other = createEmployee();
    Customer customer = createCustomer("Photo Customer");
    assign(collector, customer);
    String mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
    String theirs = tokenFor(users.findById(other.getUser().getId()).orElseThrow(), PASSWORD);
    String path = "/api/v1/customers/" + customer.getPublicId() + "/photo";

    call(get(path).with(bearer(admin))).andExpect(status().isNotFound());
    call(get("/api/v1/customers/" + customer.getPublicId()).with(bearer(admin)))
        .andExpect(jsonPath("$.data.hasPhoto").value(false));

    JsonNode link =
        body(upload(admin, path, png(2000, 1000)).andExpect(status().isOk())).get("data");
    String key = keyOf("customers", customer.getPublicId());
    assertThat(key).matches("customers/" + customer.getPublicId() + "/[0-9a-f-]{36}\\.jpg");
    assertThat(link.get("url").asText()).contains(key);
    assertThat(link.get("expiresAt").asText()).isNotBlank();
    byte[] stored = storage.objects.get(key);
    assertThat(storage.contentTypes.get(key)).isEqualTo("image/jpeg");
    BufferedImage image = ImageIO.read(new ByteArrayInputStream(stored));
    assertThat(image.getWidth()).isEqualTo(1024);
    assertThat(image.getHeight()).isEqualTo(512);

    call(get("/api/v1/customers/" + customer.getPublicId()).with(bearer(admin)))
        .andExpect(jsonPath("$.data.hasPhoto").value(true));
    call(get("/api/v1/customers?q=" + customer.getCustomerRef()).with(bearer(admin)))
        .andExpect(jsonPath("$.data[0].hasPhoto").value(true));
    call(get(path).with(bearer(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(key)));
    assertThat(
            jdbc.queryForObject(
                "SELECT after_data->>'width' FROM audit_logs WHERE action = 'CUSTOMER_PHOTO_UPDATED'"
                    + " AND entity_id = ?",
                String.class,
                customer.getPublicId().toString()))
        .isEqualTo("1024");

    // The collector sees their customer's photo; another collector gets 404 (and an audit row).
    String assigned = "/api/v1/me/customers/" + customer.getPublicId() + "/photo";
    call(get(assigned).with(bearer(mine)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(key)));
    call(get("/api/v1/me/customers/" + customer.getPublicId()).with(bearer(mine)))
        .andExpect(jsonPath("$.data.hasPhoto").value(true));
    call(get(assigned).with(bearer(theirs))).andExpect(status().isNotFound());
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE action = 'ACCESS_DENIED_SCOPE'"
                    + " AND actor_user_id = ?",
                Long.class,
                other.getUser().getId()))
        .isEqualTo(1);
    upload(mine, path, png(10, 10)).andExpect(status().isForbidden());
    call(get(path).with(bearer(mine))).andExpect(status().isForbidden());
    call(delete(path).with(bearer(mine))).andExpect(status().isForbidden());

    // Replacing writes a new object; the old one is deleted only after a commit (rolled back here).
    upload(admin, path, png(300, 300)).andExpect(status().isOk());
    String replacement = keyOf("customers", customer.getPublicId());
    assertThat(replacement).isNotEqualTo(key);
    assertThat(storage.objects).containsKeys(key, replacement);

    // Bad uploads.
    upload(admin, path, "not an image".getBytes())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("file"));
    upload(admin, path, new byte[PhotoImages.MAX_BYTES + 1])
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].message").value("must be at most 5 MB"));
    call(multipart(path).with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("file"));
    upload(admin, "/api/v1/customers/" + java.util.UUID.randomUUID() + "/photo", png(10, 10))
        .andExpect(status().isNotFound());

    // Removing.
    call(delete(path).with(bearer(admin))).andExpect(status().isNoContent());
    assertThat(keyOf("customers", customer.getPublicId())).isNull();
    call(get(path).with(bearer(admin))).andExpect(status().isNotFound());
    call(delete(path).with(bearer(admin))).andExpect(status().isNotFound());
    assertThat(
            jdbc.queryForList(
                "SELECT action FROM audit_logs WHERE entity_type = 'CUSTOMER' AND entity_id = ?"
                    + " AND action LIKE 'CUSTOMER_PHOTO%' ORDER BY id",
                String.class, customer.getPublicId().toString()))
        .containsExactly(
            "CUSTOMER_PHOTO_UPDATED", "CUSTOMER_PHOTO_UPDATED", "CUSTOMER_PHOTO_REMOVED");

    // A key can only name the row's own folder.
    em.flush();
    assertRefused(
        "ck_customers_photo_key",
        "UPDATE customers SET photo_key = 'customers/' || ?::text || '/'"
            + " || gen_random_uuid()::text || '.jpg' WHERE public_id = ?::uuid",
        java.util.UUID.randomUUID().toString(),
        customer.getPublicId().toString());
    assertRefused(
        "ck_customers_photo_key",
        "UPDATE customers SET photo_key = '../secret.jpg' WHERE public_id = ?::uuid",
        customer.getPublicId().toString());
  }

  @Test
  void employeePhotosAndTheirOwnersView() throws Exception {
    Employee employee = createEmployee();
    String own = tokenFor(users.findById(employee.getUser().getId()).orElseThrow(), PASSWORD);
    String path = "/api/v1/employees/" + employee.getPublicId() + "/photo";

    call(get("/api/v1/me/photo").with(bearer(own))).andExpect(status().isNotFound());
    upload(own, path, png(50, 80)).andExpect(status().isForbidden());
    upload(admin, path, png(50, 80)).andExpect(status().isOk());
    String key = keyOf("employees", employee.getPublicId());
    assertThat(key).startsWith("employees/" + employee.getPublicId() + "/");
    assertThat(ImageIO.read(new ByteArrayInputStream(storage.objects.get(key))).getHeight())
        .isEqualTo(80);
    call(get("/api/v1/me/photo").with(bearer(own)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.url").value(org.hamcrest.Matchers.containsString(key)));
    call(get("/api/v1/me/photo").with(bearer(admin))).andExpect(status().isNotFound());
    call(get(path).with(bearer(admin))).andExpect(status().isOk());
    call(get("/api/v1/employees/" + employee.getPublicId()).with(bearer(admin)))
        .andExpect(jsonPath("$.data.hasPhoto").value(true));
    call(get(path).with(bearer(own))).andExpect(status().isForbidden());
    call(delete(path).with(bearer(admin))).andExpect(status().isNoContent());
    assertThat(keyOf("employees", employee.getPublicId())).isNull();
    assertThat(
            jdbc.queryForList(
                "SELECT action FROM audit_logs WHERE entity_type = 'EMPLOYEE' AND entity_id = ?"
                    + " AND action LIKE 'EMPLOYEE_PHOTO%' ORDER BY id",
                String.class, employee.getPublicId().toString()))
        .containsExactly("EMPLOYEE_PHOTO_UPDATED", "EMPLOYEE_PHOTO_REMOVED");
    em.flush();
    assertRefused(
        "ck_employees_photo_key",
        "UPDATE employees SET photo_key = 'customers/' || public_id::text || '/'"
            + " || gen_random_uuid()::text || '.jpg' WHERE public_id = ?::uuid",
        employee.getPublicId().toString());
  }
}
