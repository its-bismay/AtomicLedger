package com.atomicledger;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
class IdempotencyService {
    private static final Duration CACHE_TTL = Duration.ofHours(24);
    private final JdbcTemplate jdbc;
    private final RedisCache cache;
    private final JsonCodec json;
    private final TransactionTemplate transaction;

    IdempotencyService(JdbcTemplate jdbc, RedisCache cache, JsonCodec json, TransactionTemplate transaction) {
        this.jdbc = jdbc;
        this.cache = cache;
        this.json = json;
        this.transaction = transaction;
    }

    ResponseEntity<String> execute(String key, String operation, byte[] body, Supplier<?> work) {
        if (!key.matches("[!-~]{1,255}")) {
            throw new InvalidRequestException("Idempotency-Key must contain 1 to 255 visible ASCII characters.");
        }
        String hash = hash(operation, body);
        String cacheKey = "idemp:" + key;
        String cached = cache.getIfAvailable(cacheKey);
        if (cached != null) {
            return response(json.read(cached, StoredResponse.class), hash);
        }

        StoredResponse saved = transaction.execute(status -> {
            // The transaction-scoped lock serializes the same key across application instances.
            jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))",
                    Integer.class, key);
            var existing = jdbc.query("""
                    SELECT request_hash, response_status, response_body
                    FROM idempotency_records WHERE idempotency_key = ?
                    """, (row, index) -> new StoredResponse(row.getString("request_hash"),
                    row.getInt("response_status"), row.getString("response_body")), key);
            if (!existing.isEmpty()) {
                return existing.getFirst();
            }

            StoredResponse result;
            try {
                result = new StoredResponse(hash, HttpStatus.CREATED.value(), json.write(work.get()));
            } catch (FxUnavailableException exception) {
                throw exception;
            } catch (LedgerException exception) {
                // Domain failures are raised before any financial writes.
                var problem = exception.problem();
                result = new StoredResponse(hash, problem.getStatus(), json.write(problem));
            }
            jdbc.update("""
                    INSERT INTO idempotency_records (idempotency_key, request_hash, response_status, response_body)
                    VALUES (?, ?, ?, ?)
                    """, key, result.hash(), result.status(), result.body());
            return result;
        });
        ResponseEntity<String> response = response(saved, hash);
        cache.putIfAvailable(cacheKey, json.write(saved), CACHE_TTL);
        return response;
    }

    private ResponseEntity<String> response(StoredResponse saved, String hash) {
        if (!saved.hash().equals(hash)) {
            throw new IdempotencyConflictException();
        }
        MediaType type = saved.status() >= 400 ? MediaType.APPLICATION_PROBLEM_JSON : MediaType.APPLICATION_JSON;
        return ResponseEntity.status(saved.status()).contentType(type).body(saved.body());
    }

    private String hash(String operation, byte[] body) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(operation.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return HexFormat.of().formatHex(digest.digest(body));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable.", exception);
        }
    }

    record StoredResponse(String hash, int status, String body) {}
}
