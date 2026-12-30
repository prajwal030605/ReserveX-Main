package com.reservex.reservation;

import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
class HoldRequests {
    record Result(Hold hold, String code, String detail, List<UUID> conflicts) {
        static Result accepted(Hold hold) {
            return new Result(hold, null, null, List.of());
        }

        static Result conflict(String code, String detail, List<UUID> conflicts) {
            return new Result(null, code, detail, conflicts);
        }

        Hold requireHold() {
            if (hold == null) throw new ApiFailure(HttpStatus.CONFLICT, code, detail, conflicts);
            return hold;
        }
    }

    private final JdbcTemplate db;
    private final ObjectMapper json;

    HoldRequests(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    Result once(UUID customer, String key, UUID show, List<UUID> seats, Supplier<Result> create) {
        // The request contains only UUIDs. Its sorted representation identifies the set without a hash collision.
        String fingerprint = show + "/" + seats.stream().sorted().toList();
        var claim = db.queryForList("""
                INSERT INTO idempotency_keys (user_id, operation, client_key, request_fingerprint)
                VALUES (?, 'HOLD', ?, ?) ON CONFLICT (user_id, operation, client_key) DO NOTHING RETURNING id
                """, UUID.class, customer, key, fingerprint);
        if (claim.isEmpty()) {
            // A concurrent INSERT may just have committed. Read its result in a fresh statement.
            return db.queryForObject("""
                    SELECT request_fingerprint, safe_result FROM idempotency_keys
                    WHERE user_id = ? AND operation = 'HOLD' AND client_key = ?
                    """, (rs, row) -> {
                if (!fingerprint.equals(rs.getString("request_fingerprint"))) {
                    throw new ApiFailure(HttpStatus.CONFLICT, "KEY_REUSED", "Use a new key for a different request.");
                }
                String result = rs.getString("safe_result");
                if (result == null) {
                    throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "REQUEST_PENDING",
                            "This hold is pending. Retry with the same key.");
                }
                return json.readValue(result, Result.class);
            }, customer, key);
        }

        // Deterministic conflicts have no order writes. Retain their outcome so a retry cannot buy a freed seat.
        var result = create.get();
        db.update("""
                UPDATE idempotency_keys SET resource_id = ?, response_code = ?, safe_result = ?::jsonb,
                    updated_at = clock_timestamp() WHERE id = ?
                """, result.hold() == null ? null : result.hold().orderId(), result.hold() == null ? 409 : 201,
                json.writeValueAsString(result), claim.getFirst());
        return result;
    }
}
