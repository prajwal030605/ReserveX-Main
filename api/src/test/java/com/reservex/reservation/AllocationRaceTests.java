package com.reservex.reservation;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.junit.jupiter.api.Assertions.*;

// Intentionally no @Transactional. Each buyer needs an independent commit or rollback.
class AllocationRaceTests extends ReservationFixture {
    @Value("${spring.datasource.url}") String url;
    @Value("${spring.flyway.user}") String migrator;
    @Value("${spring.flyway.password}") String migrationPassword;

    @Test
    void committedOwnerBlocksTheOtherBuyerUntilExplicitRelease() throws Exception {
        competeForA5(false);
        assertEquals(1, countOrders());
        assertEquals(alice, liveBuyer());

        transaction.executeWithoutResult(tx -> {
            assertEquals(1, db.update("""
                    UPDATE orders SET status = 'RELEASED', closed_at = clock_timestamp(), close_reason = 'Abandoned'
                    WHERE customer_id = ? AND show_id = ? AND status = 'HELD'
                    """, alice, tonight));
            assertEquals(1, db.update("""
                    UPDATE order_seats SET released_at = clock_timestamp()
                    WHERE show_seat_id = ? AND released_at IS NULL
                      AND order_id IN (SELECT id FROM orders WHERE customer_id = ? AND show_id = ?)
                    """, a5, alice, tonight));
        });
        transaction.executeWithoutResult(tx -> allocate(hold(bob, tonight), tonight, a5));
        assertEquals(bob, liveBuyer());
        assertEquals(2, countOrders());
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM order_seats a JOIN orders o ON a.order_id = o.id
                WHERE a.show_seat_id = ? AND o.customer_id = ? AND o.status = 'RELEASED'
                  AND a.released_at IS NOT NULL AND a.price_paise = 499900
                  AND a.seat_label = 'A5' AND a.section_name = 'Platinum'
                """, Integer.class, a5, alice));
    }

    @Test
    void rollbackLetsWaitingBuyerCommitWithoutAnOrphanOrder() throws Exception {
        competeForA5(true);
        assertEquals(1, countOrders());
        assertEquals(bob, liveBuyer());
        assertEquals(1, db.queryForObject("SELECT count(*) FROM order_seats WHERE show_seat_id = ?",
                Integer.class, a5));
    }

    private void competeForA5(boolean rollBackFirst) throws Exception {
        var firstInserted = new CompletableFuture<Void>();
        var secondPid = new CompletableFuture<Integer>();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = workers.submit(() -> transaction.executeWithoutResult(tx -> {
                allocate(hold(alice, tonight), tonight, a5);
                firstInserted.complete(null);
                awaitBlockedInsert(secondPid.orTimeout(4, TimeUnit.SECONDS).join());
                if (rollBackFirst) tx.setRollbackOnly();
            }));
            firstInserted.get(5, TimeUnit.SECONDS);
            var second = workers.submit(() -> transaction.executeWithoutResult(tx -> {
                db.execute("SET LOCAL lock_timeout = '5s'");
                var order = hold(bob, tonight);
                secondPid.complete(db.queryForObject("SELECT pg_backend_pid()", Integer.class));
                allocate(order, tonight, a5);
            }));
            first.get(8, TimeUnit.SECONDS);
            if (rollBackFirst) {
                second.get(8, TimeUnit.SECONDS);
            } else {
                var failure = assertThrows(ExecutionException.class, () -> second.get(8, TimeUnit.SECONDS));
                var duplicate = assertInstanceOf(DuplicateKeyException.class, failure.getCause());
                var sql = assertInstanceOf(SQLException.class, duplicate.getMostSpecificCause());
                assertEquals("23505", sql.getSQLState());
                assertTrue(sql.getMessage().contains("uq_live_allocation"));
            }
        }
    }

    private void awaitBlockedInsert(int otherPid) {
        // Observe a real wait on this connection before ending the first transaction.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        do {
            if (Boolean.TRUE.equals(db.queryForObject(
                    "SELECT pg_backend_pid() = ANY(pg_blocking_pids(?))", Boolean.class, otherPid))) return;
            try {
                Thread.sleep(10);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError(ex);
            }
        } while (System.nanoTime() < deadline);
        fail("The second insert never waited on the first transaction");
    }

    private int countOrders() {
        return db.queryForObject("SELECT count(*) FROM orders WHERE show_id = ?", Integer.class, tonight);
    }

    private UUID liveBuyer() {
        // queryForObject also fails if there are zero or multiple live rows.
        return db.queryForObject("""
                SELECT o.customer_id FROM orders o JOIN order_seats a ON a.order_id = o.id
                WHERE a.show_seat_id = ? AND a.released_at IS NULL AND o.status = 'HELD'
                """, UUID.class, a5);
    }

    @AfterEach
    void removeCommittedFixtures() throws SQLException {
        try (var connection = DriverManager.getConnection(url, migrator, migrationPassword)) {
            assertEquals("reservex_test", connection.getCatalog());
            connection.setAutoCommit(false);
            var cleanup = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            cleanup.update("DELETE FROM order_seats WHERE show_id = ?", tonight);
            cleanup.update("DELETE FROM orders WHERE show_id = ?", tonight);
            cleanup.update("DELETE FROM show_seats WHERE show_id IN (?, ?)", tonight, tomorrow);
            cleanup.update("DELETE FROM shows WHERE event_id = ?", event);
            cleanup.update("DELETE FROM events WHERE id = ?", event);
            cleanup.update("DELETE FROM seats WHERE venue_id = ?", hall);
            cleanup.update("DELETE FROM sections WHERE venue_id = ?", hall);
            cleanup.update("DELETE FROM venues WHERE id = ?", hall);
            cleanup.update("DELETE FROM user_roles WHERE user_id IN (?, ?, ?)", organizer, alice, bob);
            cleanup.update("DELETE FROM users WHERE id IN (?, ?, ?)", organizer, alice, bob);
            connection.commit();
        }
    }
}
