package com.reservex.monitoring;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("monitoring")
@EnableScheduling
class BacklogMetrics {
    private record Ages(double refund, double outbox, double lock) {}
    private static final Ages UNKNOWN = new Ages(Double.NaN, Double.NaN, Double.NaN);

    private final JdbcTemplate db;
    private volatile Ages ages = UNKNOWN;

    BacklogMetrics(JdbcTemplate db, MeterRegistry registry) {
        this.db = db;
        registry.gauge("reservex.refund.oldest.seconds", this, sample -> sample.ages.refund());
        registry.gauge("reservex.outbox.oldest.seconds", this, sample -> sample.ages.outbox());
        registry.gauge("reservex.lock.wait.seconds", this, sample -> sample.ages.lock());
    }

    // One snapshot for all readers. A scrape itself never needs a database connection.
    @Scheduled(fixedDelay = 5000)
    void sample() {
        try {
            ages = db.queryForObject("""
                    SELECT
                      COALESCE(EXTRACT(EPOCH FROM statement_timestamp() - (
                        SELECT min(created_at) FROM refunds WHERE status <> 'SUCCEEDED')), 0),
                      COALESCE(EXTRACT(EPOCH FROM statement_timestamp() - (
                        -- Hold history has no consumer. Match the delivery and cancellation workers.
                        SELECT min(CASE WHEN status = 'READY' THEN available_at ELSE lease_until END)
                        FROM outbox_events
                        WHERE (status = 'READY' AND available_at <= statement_timestamp()
                               AND topic IN ('PAYMENT_REQUESTED', 'REFUND_REQUESTED', 'BOOKING_CONFIRMED', 'SHOW_CANCELLED'))
                           OR (status = 'RUNNING' AND lease_until <= statement_timestamp()
                               AND topic IN ('PAYMENT_REQUESTED', 'REFUND_REQUESTED', 'BOOKING_CONFIRMED')))), 0),
                      COALESCE(EXTRACT(EPOCH FROM clock_timestamp() - (
                        SELECT min(l.waitstart) FROM pg_locks l JOIN pg_stat_activity a USING (pid)
                        WHERE NOT l.granted AND a.datname = current_database() AND a.usename = current_user)), 0)
                    """, (rs, n) -> new Ages(rs.getDouble(1), rs.getDouble(2), rs.getDouble(3)));
        } catch (DataAccessException unavailable) {
            ages = UNKNOWN;
        }
    }
}
