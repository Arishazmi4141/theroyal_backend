package com.theroyal.common.api;

import com.theroyal.common.error.ValidationFailedException;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

/**
 * Builds a {@link Pageable} from {@code page}, {@code size} and {@code sort=field,dir} (CLAUDE.md
 * §12): 0-based pages, at most 100 rows, and only whitelisted sort fields (API name → entity path).
 */
public final class Paging {

  public static final int MAX_SIZE = 100;

  private Paging() {}

  public static Pageable of(
      Integer page, Integer size, String sort, Map<String, String> allowed, Sort defaultSort) {
    int p = page == null ? 0 : page;
    int s = size == null ? 20 : size;
    if (p < 0) {
      throw ValidationFailedException.of("page", "must be 0 or more");
    }
    if (s < 1 || s > MAX_SIZE) {
      throw ValidationFailedException.of("size", "must be between 1 and " + MAX_SIZE);
    }
    Sort order = defaultSort;
    if (sort != null && !sort.isBlank()) {
      String[] parts = sort.split(",", 2);
      String path = allowed.get(parts[0].strip());
      if (path == null) {
        throw ValidationFailedException.of("sort", "cannot sort by '" + parts[0].strip() + "'");
      }
      String dir = parts.length > 1 ? parts[1].strip().toLowerCase(Locale.ROOT) : "asc";
      if (!dir.equals("asc") && !dir.equals("desc")) {
        throw ValidationFailedException.of("sort", "direction must be asc or desc");
      }
      order = Sort.by(dir.equals("desc") ? Sort.Direction.DESC : Sort.Direction.ASC, path);
    }
    return PageRequest.of(p, s, order);
  }
}
