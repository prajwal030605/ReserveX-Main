package com.reservex.reservation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = {"reservex.expiry.enabled=false", "reservex.simulator.refund-scenario=FAIL_ONCE"})
class ReportingIT extends HoldHttpFixture {
    private Session organizer(String number) throws Exception {
        var email = "organizer." + number + "@demo.reservex.test";
        return login(db.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, email), email);
    }

    private Reply report(Session staff, UUID performance, String query) throws Exception {
        return send(staff, "GET", "/organizer/shows/" + performance + "/analytics" + query, null, null);
    }

    private JsonNode snapshot(Session staff) throws Exception {
        return report(staff, show, "").expect(200);
    }

    private void purchase(Session owner, String order) throws Exception {
        var receipt = send(owner, "POST", "/payments", Map.of("orderId", order), "pay").expect(202);
        var path = "/payments/" + receipt.get("paymentId").asString();
        long deadline = System.nanoTime() + 10_000_000_000L;
        do {
            var status = send(owner, "GET", path, null, null).expect(200).get("status").asString();
            if (status.equals("SUCCEEDED")) return;
            assertEquals("PENDING", status);
            Thread.sleep(100);
        } while (System.nanoTime() < deadline);
        fail("The simulated purchase did not settle");
    }

    private void seats(JsonNode body, int held, int booked, int used, long value) {
        assertEquals(59, body.get("capacity").asInt());
        assertEquals(held, body.get("heldSeats").asInt());
        assertEquals(booked, body.get("bookedSeats").asInt());
        assertEquals(used, body.get("usedTickets").asInt());
        assertEquals(value, body.get("bookedPaise").asLong());
    }

    private void money(JsonNode body, long gross, long refunded, long pending) {
        assertEquals("INR", body.get("currency").asString());
        assertEquals(gross, body.get("grossPaise").asLong());
        assertEquals(refunded, body.get("refundedPaise").asLong());
        assertEquals(gross - refunded, body.get("netPaise").asLong());
        assertEquals(pending, body.get("pendingRefundPaise").asLong());
        assertEquals(pending == 0 ? 0 : 1, body.get("pendingRefundCount").asInt());
    }

    @Test
    void t14TwoSeatsProduceOneCaptureAndOneCompletedRefund() throws Exception {
        var staff = organizer("one");
        var owner = buyer();
        // The earliest performance may already have admissions from another fixture.
        var otherBefore = report(staff, otherShow, "").expect(200);
        var held = hold(owner, "pair", seat("A5"), seat("A6")).expect(201);
        var order = held.get("orderId").asString();
        var before = snapshot(staff);
        assertEquals(show.toString(), before.get("showId").asString());
        assertEquals("Asia/Kolkata", before.get("timezone").asString());
        assertTrue(Instant.parse(before.get("asOf").asString()).isBefore(Instant.parse(before.get("startsAt").asString())));
        seats(before, 2, 0, 0, 0);
        money(before, 0, 0, 0);

        purchase(owner, order);
        var paid = snapshot(staff);
        seats(paid, 0, 2, 0, 999800);
        money(paid, 999800, 0, 0);
        var otherAfter = report(staff, otherShow, "").expect(200);
        for (String field : List.of("bookedSeats", "heldSeats", "grossPaise", "netPaise", "usedTickets")) {
            assertEquals(otherBefore.get(field), otherAfter.get(field), field);
        }

        // The first refusal leaves time to read the outstanding obligation before the real worker retries.
        send(owner, "POST", "/bookings/" + order + "/cancel", Map.of("confirm", true), "cancel").expect(200);
        var waiting = snapshot(staff);
        seats(waiting, 0, 0, 0, 0);
        money(waiting, 999800, 0, 999800);
        money(report(staff, show, "?from=2000-01-01&to=2000-01-01").expect(200), 0, 0, 999800);
        long deadline = System.nanoTime() + 15_000_000_000L;
        while (System.nanoTime() < deadline && db.queryForObject("""
                SELECT r.status <> 'SUCCEEDED' FROM refunds r JOIN payments p ON p.id=r.payment_id
                WHERE p.order_id=?
                """, Boolean.class, UUID.fromString(order))) {
            Thread.sleep(100);
        }
        var settled = snapshot(staff);
        seats(settled, 0, 0, 0, 0);
        money(settled, 999800, 999800, 0);
        assertEquals(0, live(seat("A5")) + live(seat("A6")));
        System.out.println("T14 two seats, gross 999800, refunded 999800, net 0, occupied 0");
    }

    @Test
    void entryCountsOnceWithoutChangingOccupancyAndElapsedHoldsDoNotCount() throws Exception {
        var staff = organizer("one");
        var owner = buyer();
        timedHold(buyer(), -1000, seat("C3"));
        var order = timedHold(owner, 60000, seat("A5"), seat("A6"));
        purchase(owner, order.toString());
        db.update("""
                UPDATE shows SET starts_at=now()+interval '30 minutes', ends_at=now()+interval '2 hours',
                    sales_close_at=now()+interval '25 minutes' WHERE id=?
                """, show);
        var pass = send(owner, "GET", "/bookings/" + order + "/tickets", null, null)
                .expect(200).get("tickets").get(0);
        send(staff, "POST", "/organizer/shows/" + show + "/check-ins",
                Map.of("credential", pass.get("credential").asString()), "entry").expect(200);
        var current = report(staff, show, "?from=2000-01-01&to=2000-01-01").expect(200);
        seats(current, 0, 2, 1, 999800);
        money(current, 0, 0, 0);
        money(snapshot(staff), 999800, 0, 0);
    }

    @Test
    void venueMidnightSeparatesLateCaptureFromRefundCompletion() throws Exception {
        // Both UTC timestamps land exactly at midnight on the following Delhi date.
        var staff = organizer("one");
        var order = timedHold(buyer(), -1000, seat("A5"));
        db.update("UPDATE order_seats SET released_at=now() WHERE order_id=?", order);
        db.update("UPDATE orders SET status='EXPIRED', closed_at=now(), close_reason='TIMEOUT' WHERE id=?", order);
        var payment = db.queryForObject("""
                INSERT INTO payments (order_id, provider_ref, amount_paise) VALUES (?, ?, 499900) RETURNING id
                """, UUID.class, order, UUID.randomUUID().toString());
        db.update("""
                UPDATE payments SET status='SUCCEEDED', settled_at='2026-01-01 18:30:00+00', next_check_at=NULL
                WHERE id=?
                """, payment);
        var refund = db.queryForObject("""
                INSERT INTO refunds (payment_id, reason, amount_paise, operation_key)
                VALUES (?, 'LATE_CAPTURE', 499900, ?) RETURNING id
                """, UUID.class, payment, "refund/" + payment + "/1");
        db.update("UPDATE refunds SET status='PROCESSING', attempts=1 WHERE id=?", refund);
        db.update("""
                UPDATE refunds SET status='SUCCEEDED', completed_at='2026-01-02 18:30:00+00' WHERE id=?
                """, refund);
        money(report(staff, show, "?from=2026-01-01&to=2026-01-01").expect(200), 0, 0, 0);
        money(report(staff, show, "?from=2026-01-02&to=2026-01-02").expect(200), 499900, 0, 0);
        money(report(staff, show, "?from=2026-01-03&to=2026-01-03").expect(200), 0, 499900, 0);
        var both = report(staff, show, "?from=2026-01-02&to=2026-01-03").expect(200);
        money(both, 499900, 499900, 0);
        seats(both, 0, 0, 0, 0);
    }

    @Test
    void requiresCurrentOrganizerOwnershipAndValidRange() throws Exception {
        report(null, show, "").expect(401);
        report(buyer(), show, "").expect(403);
        var foreign = report(organizer("two"), show, "").expect(404);
        var staff = organizer("one");
        assertEquals("SHOW_NOT_FOUND", foreign.get("code").asString());
        assertEquals(foreign.get("code"), report(staff, UUID.randomUUID(), "").expect(404).get("code"));
        for (String bad : List.of("from=2026-01-01", "to=2026-01-01", "from=2026-02-30&to=2026-03-01",
                "from=2026-02-01&to=2026-01-01", "from=invalid&to=2026-01-01")) {
            assertEquals("INVALID_RANGE", report(staff, show, "?" + bad).expect(400).get("code").asString());
        }
        db.update("UPDATE users SET status='SUSPENDED' WHERE id=?", staff.user());
        try {
            report(staff, show, "").expect(403);
        } finally {
            db.update("UPDATE users SET status='ACTIVE' WHERE id=?", staff.user());
        }
    }
}
