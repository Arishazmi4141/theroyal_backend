package com.theroyal.common.error;

import jakarta.servlet.http.HttpServletRequest;

/** Records a permission denial (audit event ACCESS_DENIED). Implemented by the audit module. */
public interface AccessDeniedRecorder {

  void record(HttpServletRequest request);
}
