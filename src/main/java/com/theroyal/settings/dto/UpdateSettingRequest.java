package com.theroyal.settings.dto;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotNull;

/** Full replacement of a setting's value; {@code version} from the last read (409 if stale). */
public record UpdateSettingRequest(@NotNull Long version, @NotNull JsonNode value) {}
