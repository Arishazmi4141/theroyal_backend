package com.theroyal.common.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.theroyal.common.error.ConflictException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Exactly-once money-moving POSTs (D-06, docs/07 §1). The key row is inserted in the same
 * transaction as the business change, so both commit or neither does:
 *
 * <ul>
 *   <li>first request: runs the action and stores its response;
 *   <li>retry with the same key and body: the stored response is returned, nothing runs again;
 *   <li>same key, different body or endpoint: {@code 409 IDEMPOTENCY_KEY_REUSED};
 *   <li>a concurrent duplicate waits on the key row until the first one commits, then replays.
 * </ul>
 */
@Service
public class IdempotencyService {

  /** Either a fresh result or the stored body of the first request. */
  public record Result(Object body, boolean replayed) {}

  private record Stored(String endpoint, String hash, String body) {}

  private final JdbcTemplate jdbc;
  private final ObjectMapper json;

  public IdempotencyService(JdbcTemplate jdbc, ObjectMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public Result execute(
      long userId, UUID key, String endpoint, Object request, Supplier<?> action) {
    String hash = hash(request);
    int inserted =
        jdbc.update(
            """
            INSERT INTO idempotency_keys (user_id, key, endpoint, request_hash)
            VALUES (?, ?, ?, ?)
            ON CONFLICT DO NOTHING
            """,
            userId,
            key,
            endpoint,
            hash);
    if (inserted == 0) {
      return replay(userId, key, endpoint, hash);
    }
    Object result = action.get();
    jdbc.update(
        "UPDATE idempotency_keys SET response_status = 201, response_body = ?::jsonb"
            + " WHERE user_id = ? AND key = ?",
        write(result),
        userId,
        key);
    return new Result(result, false);
  }

  private Result replay(long userId, UUID key, String endpoint, String hash) {
    List<Stored> rows =
        jdbc.query(
            "SELECT endpoint, request_hash, response_body::text AS body FROM idempotency_keys"
                + " WHERE user_id = ? AND key = ?",
            (rs, i) ->
                new Stored(
                    rs.getString("endpoint"), rs.getString("request_hash"), rs.getString("body")),
            userId,
            key);
    if (rows.isEmpty()) {
      throw new ConflictException("REQUEST_IN_PROGRESS", "The same request is still running");
    }
    Stored stored = rows.get(0);
    if (!stored.endpoint().equals(endpoint) || !stored.hash().equals(hash)) {
      throw new ConflictException(
          "IDEMPOTENCY_KEY_REUSED",
          "This Idempotency-Key was already used for a different request");
    }
    if (stored.body() == null) {
      throw new ConflictException("REQUEST_IN_PROGRESS", "The same request is still running");
    }
    try {
      JsonNode body = json.readTree(stored.body());
      return new Result(body, true);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("stored idempotent response is not JSON", e);
    }
  }

  private String hash(Object request) {
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(write(request).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private String write(Object value) {
    try {
      return json.writeValueAsString(value);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("cannot serialise", e);
    }
  }
}
