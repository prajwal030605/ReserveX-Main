package com.reservex.reservation;

import java.util.List;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "reservex.expiry.enabled", havingValue = "true", matchIfMissing = true)
class HoldExpiryWorker {
    private static final Logger log = LoggerFactory.getLogger(HoldExpiryWorker.class);
    private final JdbcTemplate db;
    private final Reservations reservations;

    HoldExpiryWorker(JdbcTemplate db, Reservations reservations) {
        this.db = db;
        this.reservations = reservations;
    }

    @Scheduled(fixedDelayString = "${reservex.expiry.delay-ms:5000}")
    void sweep() {
        // Candidate scan only. Locking orders here would invert the show -> order -> inventory order.
        List<UUID> candidates;
        try {
            candidates = db.queryForList("""
                    SELECT id FROM orders WHERE status = 'HELD' AND expires_at <= statement_timestamp()
                    ORDER BY expires_at, id LIMIT 25
                    """, UUID.class);
        } catch (DataAccessException failure) {
            log.warn("Hold expiry scan unavailable. Retrying on the next cycle.");
            return;
        }

        int expired = 0;
        int deferred = 0;
        for (var id : candidates) {
            try {
                if (reservations.expire(id)) expired++;
            } catch (ApiFailure | DataAccessException | TransactionException failure) {
                // One busy or inconsistent group must not roll back unrelated work.
                deferred++;
            }
        }
        if (expired > 0) log.info("Hold expiry completed count={}", expired);
        if (deferred > 0) log.warn("Hold expiry deferred count={}", deferred);
    }
}
