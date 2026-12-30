package com.reservex.reservation;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@Transactional
class PaymentSchemaTests extends ReservationFixture {
    private UUID attempt(UUID order) {
        return db.queryForObject("""
                INSERT INTO payments (order_id, provider_ref, amount_paise)
                VALUES (?, ?, 499900) RETURNING id
                """, UUID.class, order, UUID.randomUUID().toString());
    }

    private void capture(UUID id) {
        assertEquals(1, db.update("""
                UPDATE payments SET status = 'SUCCEEDED', settled_at = clock_timestamp(), next_check_at = NULL
                WHERE id = ?
                """, id));
    }

    @Test
    void pendingAttemptIsUniquePerOrder() {
        var order = hold(alice, tonight);
        var id = attempt(order);
        assertEquals("PENDING", db.queryForObject("SELECT status FROM payments WHERE id = ?", String.class, id));
        rejected("23505", () -> attempt(order));
    }

    @Test
    void differentCapturesCannotBothApplyToOneOrder() {
        var order = hold(alice, tonight);
        var first = attempt(order);
        capture(first);
        var extra = attempt(order);
        capture(extra);
        assertEquals(1, db.update("UPDATE payments SET applied_at = clock_timestamp() WHERE id = ?", first));
        rejected("23505", () -> db.update("UPDATE payments SET applied_at = clock_timestamp() WHERE id = ?", extra));
    }

    @Test
    void successfulPaymentCannotBeReversed() {
        var id = attempt(hold(alice, tonight));
        capture(id);
        rejected("23514", () -> db.update("""
                UPDATE payments SET status = 'FAILED', failure_code = 'DECLINED' WHERE id = ?
                """, id));
    }

    @Test
    void failedAttemptAllowsAnotherAttemptButCannotBeApplied() {
        var order = hold(alice, tonight);
        var id = attempt(order);
        db.update("""
                UPDATE payments SET status = 'FAILED', settled_at = clock_timestamp(),
                    next_check_at = NULL, failure_code = 'DECLINED' WHERE id = ?
                """, id);
        assertNotEquals(id, attempt(order));
        rejected("23514", () -> db.update("UPDATE payments SET applied_at = clock_timestamp() WHERE id = ?", id));
    }

    @Test
    void providerReferenceIsUniqueAcrossOrders() {
        var id = attempt(hold(alice, tonight));
        var other = hold(bob, tonight);
        rejected("23505", () -> db.update("""
                INSERT INTO payments (order_id, provider_ref, amount_paise)
                SELECT ?, provider_ref, amount_paise FROM payments WHERE id = ?
                """, other, id));
    }

    @Test
    void runtimeCannotRewriteThePrice() {
        var id = attempt(hold(alice, tonight));
        rejected("42501", () -> db.update("UPDATE payments SET amount_paise = 1 WHERE id = ?", id));
    }

    private void refund(UUID id, long amount) {
        db.update("""
                INSERT INTO refunds (payment_id, reason, amount_paise, operation_key)
                VALUES (?, 'LATE_CAPTURE', ?, ?)
                """, id, amount, UUID.randomUUID().toString());
    }

    @Test
    void onlyOneLogicalRefundPerCapture() {
        var id = attempt(hold(alice, tonight));
        capture(id);
        refund(id, 499900);
        rejected("23505", () -> refund(id, 499900));
    }

    @Test
    void noRefundBeforeSuccess() {
        var id = attempt(hold(alice, tonight));
        rejected("23514", () -> refund(id, 499900));
    }

    @Test
    void refundMustMatchCapture() {
        var id = attempt(hold(alice, tonight));
        capture(id);
        rejected("23514", () -> refund(id, 499899));
    }

    private void ticket(UUID allocation) {
        db.update("""
                INSERT INTO tickets (order_seat_id, ticket_ref, token_digest)
                VALUES (?, ?, ?)
                """, allocation, UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    @Test
    void aHoldCannotIssueATicket() {
        var allocation = allocate(hold(alice, tonight), tonight, a5);
        rejected("23514", () -> ticket(allocation));
    }

    @Test
    void onlyOneTicketPerPaidAllocation() {
        var order = hold(alice, tonight);
        var allocation = allocate(order, tonight, a5);
        var id = attempt(order);
        capture(id);
        db.update("UPDATE payments SET applied_at = clock_timestamp() WHERE id = ?", id);
        db.update("UPDATE orders SET status = 'CONFIRMED', confirmed_at = clock_timestamp(), booking_ref = ? WHERE id = ?",
                UUID.randomUUID().toString(), order);
        ticket(allocation);
        rejected("23505", () -> ticket(allocation));
    }

    @Test
    void aChargeCannotStartAtAnotherPrice() {
        var order = hold(alice, tonight);
        rejected("23514", () -> db.update("""
                INSERT INTO payments (order_id, provider_ref, amount_paise) VALUES (?, ?, 1)
                """, order, UUID.randomUUID().toString()));
    }

    @Test
    void providerResultCannotBeSettledAgain() {
        var id = db.queryForObject("""
                INSERT INTO simulator_operations
                    (operation_key, operation_type, external_ref, amount_paise, currency, scenario, outcome, ready_at, final_at)
                VALUES ('charge/one', 'CHARGE', 'sim-one', 499900, 'INR', 'SUCCESS', 'SUCCEEDED', now(), now())
                RETURNING id
                """, UUID.class);
        rejected("23514", () -> db.update("UPDATE simulator_operations SET final_at = clock_timestamp() WHERE id = ?", id));
    }

    @Test
    void delayedOutcomeCannotSettleEarly() {
        var id = db.queryForObject("""
                INSERT INTO simulator_operations
                    (operation_key, operation_type, external_ref, amount_paise, currency, scenario, outcome, ready_at)
                VALUES ('charge/two', 'CHARGE', 'sim-two', 499900, 'INR', 'DELAYED_SUCCESS', 'PENDING',
                        now() + interval '1 hour') RETURNING id
                """, UUID.class);
        rejected("23514", () -> db.update("""
                UPDATE simulator_operations SET outcome = 'SUCCEEDED', final_at = ready_at WHERE id = ?
                """, id));
    }

    @Test
    void eventsAndLedgerCannotBeErasedOrRepriced() {
        for (var table : new String[]{"payments", "payment_events", "refunds", "tickets", "simulator_operations"}) {
            assertFalse(db.queryForObject("SELECT has_table_privilege(?, 'DELETE')", Boolean.class, table));
        }
        assertFalse(db.queryForObject("SELECT has_any_column_privilege('payment_events', 'UPDATE')", Boolean.class));
        rejected("42501", () -> db.update("UPDATE simulator_operations SET amount_paise = 1"));
    }
}
