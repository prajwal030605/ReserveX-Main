package com.reservex.ticket;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class TicketIssuer {
    private final JdbcTemplate db;
    private final SecretKeySpec key;

    TicketIssuer(JdbcTemplate db, @Value("${reservex.tickets.signing-key}") String secret) {
        this.db = db;
        if (!secret.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalStateException("Configure the ReserveX ticket signing key.");
        }
        key = new SecretKeySpec(HexFormat.of().parseHex(secret), "HmacSHA256");
    }

    // Join the booking decision. Any missing seat or failed insert rolls back the whole purchase.
    @Transactional(propagation = Propagation.MANDATORY)
    public void issue(UUID order, int expected, Timestamp at) {
        var allocations = db.queryForList("""
                SELECT id FROM order_seats WHERE order_id = ? AND released_at IS NULL ORDER BY show_seat_id
                """, UUID.class, order);
        if (allocations.size() != expected) throw new IllegalStateException("Incomplete booking group.");
        for (var allocation : allocations) {
            var id = UUID.randomUUID();
            db.update("""
                    INSERT INTO tickets (id, order_seat_id, ticket_ref, token_digest, token_version, created_at, updated_at)
                    VALUES (?, ?, ?, ?, 1, ?, ?)
                    """, id, allocation, "T-" + UUID.randomUUID(), digest(credential(id, 1)), at, at);
        }
    }

    // The public reference is separate. Only the backend can reproduce the opaque admission value.
    String credential(UUID ticket, int version) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            var input = ("reservex/ticket/" + version + "/" + ticket).getBytes(StandardCharsets.US_ASCII);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(input));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Ticket signing unavailable.", failure);
        }
    }

    static String digest(String credential) {
        try {
            byte[] bytes = credential.getBytes(StandardCharsets.US_ASCII);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("Ticket digest unavailable.", failure);
        }
    }
}
