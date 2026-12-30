package com.reservex.payment;

import java.util.UUID;

import com.reservex.db.ShortTransactions;
import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

@Component
class AdminCommands {
    record Input(JsonNode confirm, String reason) {}
    record Accepted(UUID id, String status) {}

    private final JdbcTemplate db;
    private final ShortTransactions transactions;

    AdminCommands(JdbcTemplate db, ShortTransactions transactions) {
        this.db = db;
        this.transactions = transactions;
    }

    Accepted run(UUID actor, String action, UUID id, String key, Input input, Runnable operation) {
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_KEY", "Supply a key for this operation.");
        }
        String reason = input.reason() == null ? "" : input.reason().strip();
        if (reason.isEmpty() || reason.length() > 300 || reason.indexOf(0) >= 0
                || input.confirm() == null || !input.confirm().isBoolean()) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_INPUT",
                    "Include confirmation and a reason up to 300 characters.");
        }
        if (!input.confirm().asBoolean()) {
            throw new ApiFailure(HttpStatus.UNPROCESSABLE_CONTENT, "CONFIRM_REQUIRED", "Confirm this action first.");
        }
        String entity = switch (action) {
            case "RECONCILE_PAYMENT" -> "PAYMENT";
            case "RETRY_REFUND" -> "REFUND";
            case "CANCEL_SHOW" -> "SHOW";
            default -> throw new IllegalArgumentException("Unsupported operation");
        };
        return transactions.run("OPERATION_BUSY", () -> {
            // A unique request key serializes competing retries. Only committed actions have receipts.
            var claims = db.queryForList("""
                    INSERT INTO idempotency_keys(user_id, operation, client_key, request_fingerprint)
                    VALUES (?, ?, ?, ?::uuid || '/' || encode(sha256(convert_to(?, 'UTF8')), 'hex'))
                    ON CONFLICT (user_id, operation, client_key) DO NOTHING RETURNING id
                    """, UUID.class, actor, action, key, id, reason);
            if (claims.isEmpty()) {
                boolean matches = db.queryForObject("""
                        SELECT request_fingerprint = (?::uuid || '/' || encode(sha256(convert_to(?, 'UTF8')), 'hex')) AND response_code = 202
                        FROM idempotency_keys WHERE user_id=? AND operation=? AND client_key=?
                        """, Boolean.class, id, reason, actor, action, key);
                if (!matches) {
                    throw new ApiFailure(HttpStatus.CONFLICT, "KEY_REUSED", "Use a fresh key for changed input.");
                }
            } else {
                var request = claims.getFirst();
                operation.run();
                db.update("""
                        INSERT INTO audit_log(actor_id, action, entity_type, entity_id, request_id, reason, safe_details)
                        VALUES (?, ?, ?, ?, ?, ?, '{}'::jsonb)
                        """, actor, action, entity, id, request, reason);
                db.update("""
                        UPDATE idempotency_keys SET response_code=202, resource_id=?,
                            safe_result=jsonb_build_object('id', ?::uuid, 'status', 'ACCEPTED'), updated_at=clock_timestamp()
                        WHERE id=?
                        """, id, id, request);
            }
            return new Accepted(id, "ACCEPTED");
        });
    }
}
