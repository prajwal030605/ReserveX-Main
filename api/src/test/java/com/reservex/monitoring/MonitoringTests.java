package com.reservex.monitoring;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import javax.sql.DataSource;

import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0", "spring.datasource.hikari.maximum-pool-size=1"
})
@ActiveProfiles({"test", "monitoring"})
class MonitoringTests {
    @Value("${local.server.port}") int api;
    @Value("${local.management.port}") int management;
    @Autowired MeterRegistry registry;

    @Test
    void onlyThePrivateListenerExportsMetrics(@Autowired BookingMetrics metrics) throws Exception {
        String marker = UUID.randomUUID().toString();
        try (var client = HttpClient.newHttpClient()) {
            var health = get(client, api, "/api/v1/health?test=" + marker);
            assertThat(health.statusCode()).isEqualTo(200);
            String id = health.headers().firstValue("X-Request-Id").orElseThrow();
            assertThat(get(client, api, "/actuator/prometheus").statusCode()).isEqualTo(404);
            for (String path : new String[]{"/actuator", "/actuator/env", "/actuator/health", "/actuator/metrics"}) {
                assertThat(get(client, management, path).statusCode()).as(path).isEqualTo(404);
            }
            metrics.timeSeatLock(() -> 1);
            var scrape = get(client, management, "/actuator/prometheus");
            assertThat(scrape.statusCode()).isEqualTo(200);
            assertThat(scrape.body()).contains("reservex_api_duration_seconds_bucket",
                    "reservex_seat_lock_seconds_bucket", "reservex_holds_won_total",
                    "hikaricp_connections_active", "reservex_refund_oldest_seconds")
                    .doesNotContain(marker, id, "/api/v1/", "jvm_memory", "http_server_requests");
        }
    }

    @Test
    void rolledBackActivityDoesNotCount(@Autowired TransactionTemplate tx, @Autowired BookingMetrics metrics) {
        var won = registry.get("reservex.holds.won").counter();
        var reopened = registry.get("reservex.payments.reconciled").counter();
        double previous = won.count();
        double initial = reopened.count();
        tx.executeWithoutResult(status -> {
            metrics.won();
            metrics.reconciled(3);
            status.setRollbackOnly();
        });
        assertThat(won.count()).isEqualTo(previous);
        assertThat(reopened.count()).isEqualTo(initial);
        tx.executeWithoutResult(status -> {
            metrics.won();
            metrics.reconciled(2);
            assertThat(won.count()).isEqualTo(previous);
        });
        assertThat(won.count()).isEqualTo(previous + 1);
        assertThat(reopened.count()).isEqualTo(initial + 2);
    }

    @Test
    @Transactional
    void outboxLagMeasuresOnlyWorkAWorkerCanClaim(
            @Autowired BacklogMetrics backlog, @Autowired JdbcTemplate db) {
        // Shadow the queue inside this transaction. Leave every existing row untouched.
        db.execute("CREATE TEMP TABLE outbox_events (LIKE reservex.outbox_events INCLUDING DEFAULTS) ON COMMIT DROP");
        db.update("""
                INSERT INTO pg_temp.outbox_events (topic, aggregate_id, dedupe_key, payload, available_at)
                VALUES ('HOLD_CREATED', gen_random_uuid(), 'history', '{}', now() - interval '1 day'),
                       ('PAYMENT_REQUESTED', gen_random_uuid(), 'later', '{}', now() + interval '1 day'),
                       ('REFUND_REQUESTED', gen_random_uuid(), 'due', '{}', now() - interval '1 minute')
                """);
        backlog.sample();
        var lag = registry.get("reservex.outbox.oldest.seconds").gauge();
        assertThat(lag.value()).isBetween(60.0, 90.0);
        db.update("UPDATE pg_temp.outbox_events SET status = 'DONE' WHERE dedupe_key = 'due'");
        backlog.sample();
        assertThat(lag.value()).isZero();
        db.update("""
                UPDATE pg_temp.outbox_events SET status = 'RUNNING', lease_until = now() - interval '2 minutes'
                WHERE dedupe_key = 'later'
                """);
        backlog.sample();
        assertThat(lag.value()).isBetween(120.0, 150.0);
    }

    @Test
    void unavailableDatabaseProducesUnknownAgesAndRecovers(
            @Autowired BacklogMetrics backlog, @Autowired DataSource pool) throws Exception {
        var lag = registry.get("reservex.outbox.oldest.seconds").gauge();
        try (var held = pool.getConnection()) {
            backlog.sample();
            assertThat(lag.value()).isNaN();
        }
        backlog.sample();
        assertThat(lag.value()).isNotNegative();
    }

    private HttpResponse<String> get(HttpClient client, int port, String path) throws Exception {
        var uri = URI.create("http://127.0.0.1:" + port + path);
        return client.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
    }
}
