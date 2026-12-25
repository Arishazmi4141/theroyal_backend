package com.theroyal.photo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.support.InMemoryPhotoStorage;
import com.theroyal.support.IntegrationTest;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Owner request 2026-12-22 (V18): a customer's optional nominee (name, mobile, Aadhaar photo for
 * admins only) and a loan's disbursement photo (proof the money was handed over; replaced, never
 * removed).
 */
class NomineeAndDisbursementPhotoIT extends IntegrationTest {

  @Autowired InMemoryPhotoStorage storage;

  String admin;

  @BeforeEach
  void setUp() throws Exception {
    admin = adminToken();
  }

  ResultActions upload(String token, String path, byte[] bytes) throws Exception {
    return call(
        multipart(path)
            .file(new MockMultipartFile("file", "proof.png", "image/png", bytes))
            .with(bearer(token)));
  }

  @Test
  void nomineeDetailsAreOptionalValidatedAndAdminOnly() throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("fullName", "Nominee Customer");
    body.put("mobile", "9123456780");
    body.put("address", "12 Market Road");
    body.put("city", "Lucknow");
    // Without a nominee: all three stay empty.
    JsonNode plain =
        body(call(postJson("/api/v1/customers", toJson(body)).bearer(admin))
                .andExpect(status().isCreated()))
            .get("data");
    assertThat(plain.get("nomineeName").isNull()).isTrue();
    assertThat(plain.get("nomineeMobile").isNull()).isTrue();
    assertThat(plain.get("hasNomineeIdPhoto").asBoolean()).isFalse();

    body.put("nomineeMobile", "12345");
    call(postJson("/api/v1/customers", toJson(body)).bearer(admin))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("nomineeMobile"));

    body.put("nomineeName", "  Sunita Devi ");
    body.put("nomineeMobile", "+91 98765 43210");
    JsonNode created =
        body(call(postJson("/api/v1/customers", toJson(body)).bearer(admin))
                .andExpect(status().isCreated()))
            .get("data");
    assertThat(created.get("nomineeName").asText()).isEqualTo("Sunita Devi");
    assertThat(created.get("nomineeMobile").asText()).isEqualTo("9876543210");
    String id = created.get("publicId").asText();

    // The update is a full replacement: leaving the nominee out clears it.
    Map<String, Object> update = new LinkedHashMap<>(body);
    update.remove("nomineeName");
    update.remove("nomineeMobile");
    update.put("version", created.get("version").asLong());
    update.put("joiningDate", created.get("joiningDate").asText());
    call(put("/api/v1/customers/" + id)
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(update)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.nomineeName").isEmpty());
    // The audit row masks the nominee's mobile.
    String before =
        jdbc.queryForObject(
            "SELECT before_data->>'nomineeMobile' FROM audit_logs"
                + " WHERE action = 'CUSTOMER_UPDATED' AND entity_id = ?",
            String.class,
            id);
    assertThat(before).isEqualTo("9876543210");
    call(get("/api/v1/audit-logs?entityId=" + id).with(bearer(admin)))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.data[0].summary")
                .value(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("98765"))));
  }

  @Test
  void theNomineesAadhaarPhotoIsStoredLargerAndNeverShownToCollectors() throws Exception {
    Employee collector = createEmployee();
    Customer customer = createCustomer("Aadhaar Customer");
    assign(collector, customer);
    String mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
    String path = "/api/v1/customers/" + customer.getPublicId() + "/nominee-id-photo";

    call(get(path).with(bearer(admin))).andExpect(status().isNotFound());
    body(upload(admin, path, PhotoIT.png(3200, 2000)).andExpect(status().isOk()));
    String key =
        jdbc.queryForObject(
            "SELECT nominee_id_photo_key FROM customers WHERE id = ?",
            String.class,
            customer.getId());
    assertThat(key).matches("nominee-ids/" + customer.getPublicId() + "/[0-9a-f-]{36}\\.jpg");
    BufferedImage image = ImageIO.read(new ByteArrayInputStream(storage.objects.get(key)));
    assertThat(image.getWidth()).isEqualTo(PhotoImages.DOCUMENT_SIDE);
    call(get("/api/v1/customers/" + customer.getPublicId()).with(bearer(admin)))
        .andExpect(jsonPath("$.data.hasNomineeIdPhoto").value(true));
    call(get(path).with(bearer(admin))).andExpect(status().isOk());

    // Collectors: no upload, no read, and the assigned view carries no nominee data.
    upload(mine, path, PhotoIT.png(10, 10)).andExpect(status().isForbidden());
    call(get(path).with(bearer(mine))).andExpect(status().isForbidden());
    call(get("/api/v1/me/customers/" + customer.getPublicId()).with(bearer(mine)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.nomineeName").doesNotExist())
        .andExpect(jsonPath("$.data.hasNomineeIdPhoto").doesNotExist());

    // The key must be in the customer's own folder.
    assertRefused(
        "ck_customers_nominee_id_photo_key",
        "UPDATE customers SET nominee_id_photo_key = ? WHERE id = ?",
        "nominee-ids/" + UUID.randomUUID() + "/" + UUID.randomUUID() + ".jpg",
        customer.getId());

    call(delete(path).with(bearer(admin))).andExpect(status().isNoContent());
    call(get(path).with(bearer(admin))).andExpect(status().isNotFound());
    assertThat(
            jdbc.queryForList(
                "SELECT action FROM audit_logs WHERE entity_id = ? ORDER BY at, id",
                String.class,
                customer.getPublicId().toString()))
        .contains("CUSTOMER_NOMINEE_ID_PHOTO_UPDATED", "CUSTOMER_NOMINEE_ID_PHOTO_REMOVED");
  }

  @Test
  void aLoansDisbursementPhotoIsAddedReplacedAndNeverRemoved() throws Exception {
    Employee collector = createEmployee();
    Customer customer = createCustomer("Proof Customer");
    assign(collector, customer);
    String mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
    Map<String, Object> loan = new LinkedHashMap<>();
    loan.put("customerId", customer.getPublicId().toString());
    loan.put("principal", "20000.00");
    loan.put("inputMode", "TOTAL");
    loan.put("totalPayable", "24000.00");
    loan.put("installmentCount", 120);
    loan.put("disbursementMethod", "UPI");
    JsonNode created =
        body(call(post("/api/v1/loans/daily")
                    .with(bearer(admin))
                    .header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(toJson(loan)))
                .andExpect(status().isCreated()))
            .get("data");
    String no = created.get("loanNumber").asText();
    String publicId = created.get("publicId").asText();
    String path = "/api/v1/loans/" + no + "/disbursement-photo";

    call(get(path).with(bearer(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.present").value(false))
        .andExpect(jsonPath("$.data.url").isEmpty());

    // A phone screenshot keeps 1600 px on its long side.
    upload(admin, path, PhotoIT.png(1080, 2400))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.present").value(true));
    String first =
        jdbc.queryForObject(
            "SELECT photo_key FROM loan_disbursement_photos p JOIN loan_accounts l"
                + " ON l.id = p.loan_id WHERE l.loan_number = ?",
            String.class,
            no);
    assertThat(first).matches("loans/" + publicId + "/[0-9a-f-]{36}\\.jpg");
    BufferedImage image = ImageIO.read(new ByteArrayInputStream(storage.objects.get(first)));
    assertThat(image.getHeight()).isEqualTo(PhotoImages.DOCUMENT_SIDE);

    // Replacing keeps one row; the old object goes only after the commit (rolled back here).
    upload(admin, path, PhotoIT.png(600, 400)).andExpect(status().isOk());
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM loan_disbursement_photos p JOIN loan_accounts l"
                    + " ON l.id = p.loan_id WHERE l.loan_number = ?",
                Long.class,
                no))
        .isEqualTo(1L);
    call(get(path).with(bearer(admin)))
        .andExpect(jsonPath("$.data.present").value(true))
        .andExpect(jsonPath("$.data.uploadedAt").isNotEmpty());

    // Collectors can neither add nor read it; there is no delete endpoint.
    upload(mine, path, PhotoIT.png(10, 10)).andExpect(status().isForbidden());
    call(get(path).with(bearer(mine))).andExpect(status().isForbidden());
    call(delete(path).with(bearer(admin))).andExpect(status().isMethodNotAllowed());
    call(get("/api/v1/loans/DL-1999-99999/disbursement-photo").with(bearer(admin)))
        .andExpect(status().isNotFound());

    // Database guards: never deleted, own folder only.
    Long loanId =
        jdbc.queryForObject("SELECT id FROM loan_accounts WHERE loan_number = ?", Long.class, no);
    assertRefused(
        "never deleted", "DELETE FROM loan_disbursement_photos WHERE loan_id = ?", loanId);
    assertRefused(
        "own folder",
        "UPDATE loan_disbursement_photos SET photo_key = ? WHERE loan_id = ?",
        "loans/" + UUID.randomUUID() + "/" + UUID.randomUUID() + ".jpg",
        loanId);
    assertThat(
            jdbc.queryForList(
                "SELECT action FROM audit_logs WHERE entity_id = ? ORDER BY at, id",
                String.class,
                no))
        .containsSubsequence(
            "LOAN_CREATED", "LOAN_DISBURSEMENT_PHOTO_UPDATED", "LOAN_DISBURSEMENT_PHOTO_UPDATED");
  }
}
