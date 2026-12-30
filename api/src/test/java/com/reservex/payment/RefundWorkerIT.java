package com.reservex.payment;

import java.util.Map;
import java.util.UUID;

import com.reservex.reservation.HoldHttpFixture;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = {"reservex.expiry.enabled=false", "reservex.simulator.refund-scenario=FAIL_ONCE"})
class RefundWorkerIT extends HoldHttpFixture {
    @Test
    void realWorkerRetriesAfterDefinitiveFailureWithoutRestoringTheBooking() throws Exception {
        var owner = buyer();
        var order = timedHold(owner, 60000, seat("A5"), seat("A6"));
        send(owner, "POST", "/payments", Map.of("orderId", order), "pay").expect(202);
        var path = "/bookings/" + order;
        var first = send(owner, "POST", path + "/cancel", Map.of("confirm", true), "cancel").expect(200);
        var refund = UUID.fromString(first.get("refundId").asString());
        long end = System.nanoTime() + 15_000_000_000L;
        boolean waiting = false;
        while (System.nanoTime() < end) {
            var row = db.queryForMap("SELECT status, attempts FROM refunds WHERE id=?", refund);
            if ("SUCCEEDED".equals(row.get("status"))) break;
            if ("QUEUED".equals(row.get("status")) && Integer.valueOf(1).equals(row.get("attempts"))) {
                waiting = true;
                assertEquals("CANCELLED", status(order));
                assertEquals(0, live(seat("A5")));
                assertEquals(0, live(seat("A6")));
            }
            Thread.sleep(100);
        }
        var current = send(owner, "GET", path, null, null).expect(200);
        assertEquals("SUCCEEDED", current.get("refundStatus").asString());
        assertTrue(waiting);
        assertEquals(2, current.get("refundAttempts").asInt());
        assertTrue(current.hasNonNull("refundCompletedAt"));
        assertEquals("VOID", current.get("ticketStatus").asString());
        assertEquals(first, send(owner, "POST", path + "/cancel", Map.of("confirm", true), "cancel").expect(200));
        assertEquals(999800, db.queryForObject("""
                SELECT sum(amount_paise) FROM simulator_operations
                WHERE operation_type='REFUND' AND outcome='SUCCEEDED'
                """, Long.class));
        assertEquals(2, db.queryForObject("""
                SELECT count(*) FROM audit_log WHERE entity_id=? AND action IN ('REFUND_FAILED','REFUND_SUCCEEDED')
                """, Integer.class, refund));
    }
}
