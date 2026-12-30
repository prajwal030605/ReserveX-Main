package com.reservex.ticket;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;

class TicketIssuerTests {
    private String key() {
        return HexFormat.of().formatHex(new SecureRandom().generateSeed(32));
    }

    @Test
    void sameKeyAndTicketRecoverTheSameDigestAcrossInstances() {
        var id = UUID.randomUUID();
        var secret = key();
        var first = new TicketIssuer(new JdbcTemplate(), secret);
        var restarted = new TicketIssuer(new JdbcTemplate(), secret);
        var code = first.credential(id, 1);
        var digest = TicketIssuer.digest(code);
        assertTrue(digest.matches("[a-f0-9]{64}"));
        assertTrue(digest.equals(TicketIssuer.digest(restarted.credential(id, 1))));
        assertFalse(code.contains(id.toString()));
        assertFalse(code.equals(digest));
    }

    @Test
    void keyTicketAndVersionEachChangeTheCredential() {
        var id = UUID.randomUUID();
        var issuer = new TicketIssuer(new JdbcTemplate(), key());
        var code = issuer.credential(id, 1);
        assertFalse(code.equals(issuer.credential(id, 2)));
        assertFalse(code.equals(issuer.credential(UUID.randomUUID(), 1)));
        assertFalse(code.equals(new TicketIssuer(new JdbcTemplate(), key()).credential(id, 1)));
    }

    @Test
    void invalidConfigurationFailsClosed() {
        assertThrows(IllegalStateException.class, () -> new TicketIssuer(new JdbcTemplate(), ""));
        assertThrows(IllegalStateException.class, () -> new TicketIssuer(new JdbcTemplate(), "x".repeat(64)));
    }
}
