package com.theroyal.common.api;

import org.springframework.data.domain.Page;

/** Paging metadata of a list response. */
public record PageMeta(int page, int size, long totalElements, int totalPages) {

  public static PageMeta of(Page<?> page) {
    return new PageMeta(
        page.getNumber(), page.getSize(), page.getTotalElements(), page.getTotalPages());
  }
}
