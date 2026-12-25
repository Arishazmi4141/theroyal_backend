package com.theroyal.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.data.domain.Page;

/**
 * Success envelope (CLAUDE.md §12): {@code {"success": true, "data": …, "meta": …}}.
 *
 * @param <T> payload type (always a DTO, never an entity)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiResponse<T>(boolean success, T data, PageMeta meta) {

  public static <T> ApiResponse<T> ok(T data) {
    return new ApiResponse<>(true, data, null);
  }

  /** Wraps a page's content and copies its paging numbers into {@code meta}. */
  public static <T> ApiResponse<java.util.List<T>> page(Page<T> page) {
    return new ApiResponse<>(true, page.getContent(), PageMeta.of(page));
  }
}
