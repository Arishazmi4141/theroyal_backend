package com.theroyal.settings.value;

import com.theroyal.common.text.Texts;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code business.profile}: shown on receipts and print-outs (A-29 tab 1). */
public record BusinessProfile(
    @NotBlank @Size(max = 120) String name,
    @Size(max = 300) String address,
    @Size(max = 20) String phone,
    @Size(max = 300) String receiptFooter) {

  public BusinessProfile {
    name = Texts.clean(name);
    address = Texts.cleanMultiline(address);
    phone = Texts.clean(phone);
    receiptFooter = Texts.cleanMultiline(receiptFooter);
  }
}
