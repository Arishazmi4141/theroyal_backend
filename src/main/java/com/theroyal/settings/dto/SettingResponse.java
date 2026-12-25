package com.theroyal.settings.dto;

import java.time.Instant;

/** A setting with its typed value and the version to send back on update. */
public record SettingResponse(String key, Object value, long version, Instant updatedAt) {}
