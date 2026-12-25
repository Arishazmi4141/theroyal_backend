package com.theroyal.settings.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.audit.service.Changes;
import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.settings.dto.SettingResponse;
import com.theroyal.settings.dto.UpdateSettingRequest;
import com.theroyal.settings.entity.SystemSetting;
import com.theroyal.settings.repository.SystemSettingRepository;
import com.theroyal.settings.value.BusinessProfile;
import com.theroyal.settings.value.CollectionPolicy;
import com.theroyal.settings.value.LoanDefaults;
import com.theroyal.settings.value.SettingKey;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * System settings (SYS-03). Values are JSON documents validated against their {@link SettingKey}
 * type before they are stored, so readers always get a well-formed, typed value.
 */
@Service
public class SettingsService {

  private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

  private final SystemSettingRepository settings;
  private final ObjectMapper json;
  private final Validator validator;
  private final AuditService audit;

  public SettingsService(
      SystemSettingRepository settings,
      ObjectMapper json,
      Validator validator,
      AuditService audit) {
    this.settings = settings;
    this.json = json;
    this.validator = validator;
    this.audit = audit;
  }

  // ------------------------------------------------------------------ typed reads (internal)

  @Transactional(readOnly = true)
  public LoanDefaults loanDefaults() {
    return read(SettingKey.LOAN_DEFAULTS, LoanDefaults.class);
  }

  @Transactional(readOnly = true)
  public CollectionPolicy collectionPolicy() {
    return read(SettingKey.COLLECTION_POLICY, CollectionPolicy.class);
  }

  @Transactional(readOnly = true)
  public BusinessProfile businessProfile() {
    return read(SettingKey.BUSINESS_PROFILE, BusinessProfile.class);
  }

  // ------------------------------------------------------------------ API

  @Transactional(readOnly = true)
  public List<SettingResponse> list() {
    return Arrays.stream(SettingKey.values())
        .sorted(Comparator.comparing(SettingKey::key))
        .map(k -> toResponse(k, load(k)))
        .toList();
  }

  @Transactional(readOnly = true)
  public SettingResponse get(String key) {
    SettingKey k = known(key);
    return toResponse(k, load(k));
  }

  @Transactional
  public SettingResponse update(
      String key, UpdateSettingRequest request, AuthenticatedUser actor, ClientInfo client) {
    SettingKey k = known(key);
    Object value = parse(k, request.value());
    SystemSetting setting =
        settings.findByKeyForUpdate(k.key()).orElseThrow(() -> new NotFoundException("Setting"));
    if (request.version() != setting.getVersion()) {
      throw new ConflictException(
          "VERSION_CONFLICT", "This setting was changed by someone else. Reload and try again.");
    }
    Map<String, Object> before = setting.getValue();
    Map<String, Object> after = json.convertValue(value, MAP);
    setting.replace(after, actor.userId());
    settings.flush();
    Changes changes = Changes.between(before, after);
    if (!changes.isEmpty()) {
      audit.record(
          AuditEntry.of(AuditAction.SETTING_UPDATED)
              .actor(actor.userId(), actor.role())
              .entity("SETTING", k.key())
              .before(changes.before())
              .after(changes.after())
              .client(client)
              .build());
    }
    return toResponse(k, setting);
  }

  // ------------------------------------------------------------------ helpers

  private <T> T read(SettingKey key, Class<T> type) {
    return type.cast(json.convertValue(load(key).getValue(), key.type()));
  }

  private SystemSetting load(SettingKey key) {
    return settings
        .findById(key.key())
        .orElseThrow(() -> new IllegalStateException("Setting missing: " + key.key()));
  }

  private static SettingKey known(String key) {
    return SettingKey.fromKey(key).orElseThrow(() -> new NotFoundException("Setting"));
  }

  /** JSON → typed value, then bean validation; every problem becomes a {@code value.*} field. */
  private Object parse(SettingKey key, JsonNode node) {
    if (node == null || !node.isObject()) {
      throw ValidationFailedException.of("value", "must be an object");
    }
    Object value;
    try {
      value = json.treeToValue(node, key.type());
    } catch (UnrecognizedPropertyException e) {
      throw ValidationFailedException.of(path(e), "is not a known field");
    } catch (InvalidFormatException e) {
      throw ValidationFailedException.of(path(e), "has an invalid value");
    } catch (MismatchedInputException e) {
      throw ValidationFailedException.of(path(e), "has the wrong type");
    } catch (JsonProcessingException e) {
      throw ValidationFailedException.of("value", "is not valid");
    }
    if (value == null) {
      throw ValidationFailedException.of("value", "must be an object");
    }
    var violations = validator.validate(value);
    if (!violations.isEmpty()) {
      throw new ValidationFailedException(
          violations.stream()
              .sorted(Comparator.comparing(v -> v.getPropertyPath().toString()))
              .map(SettingsService::detail)
              .toList());
    }
    return value;
  }

  private static FieldDetail detail(ConstraintViolation<Object> v) {
    String path = v.getPropertyPath().toString().replaceAll("<[^>]*>", "");
    return new FieldDetail(path.isEmpty() ? "value" : "value." + path, v.getMessage());
  }

  private static String path(MismatchedInputException e) {
    String p =
        e.getPath().stream()
            .map(r -> r.getFieldName() != null ? r.getFieldName() : "[" + r.getIndex() + "]")
            .collect(Collectors.joining("."))
            .replace(".[", "[");
    return p.isEmpty() ? "value" : "value." + p;
  }

  private SettingResponse toResponse(SettingKey key, SystemSetting setting) {
    Object typed = json.convertValue(setting.getValue(), key.type());
    return new SettingResponse(key.key(), typed, setting.getVersion(), setting.getUpdatedAt());
  }
}
