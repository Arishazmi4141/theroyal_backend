package com.theroyal.audit.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.common.error.AccessDeniedRecorder;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

/** Audits 403s raised by {@code @PreAuthorize}. Failing to audit never changes the response. */
@Component
public class AuditAccessDeniedRecorder implements AccessDeniedRecorder {

  private static final Logger log = LoggerFactory.getLogger(AuditAccessDeniedRecorder.class);
  private static final int MAX_PATH = 200;

  private final AuditService audit;
  private final ClientInfoResolver clientInfo;

  public AuditAccessDeniedRecorder(AuditService audit, ClientInfoResolver clientInfo) {
    this.audit = audit;
    this.clientInfo = clientInfo;
  }

  @Override
  public void record(HttpServletRequest request) {
    try {
      Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
      AuditEntry.Builder entry = AuditEntry.of(AuditAction.ACCESS_DENIED);
      if (authentication != null
          && authentication.getPrincipal() instanceof AuthenticatedUser user) {
        entry.actor(user.userId(), user.role());
      }
      String path = request.getRequestURI();
      if (path.length() > MAX_PATH) {
        path = path.substring(0, MAX_PATH);
      }
      Map<String, Object> details = new LinkedHashMap<>();
      details.put("method", request.getMethod());
      details.put("path", path);
      audit.record(entry.after(details).client(clientInfo.resolve(request)).build());
    } catch (RuntimeException e) {
      log.warn("Could not audit an access denial: {}", e.getClass().getSimpleName());
    }
  }
}
