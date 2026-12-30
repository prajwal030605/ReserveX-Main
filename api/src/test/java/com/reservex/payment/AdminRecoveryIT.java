package com.reservex.payment;

import java.util.Map;
import java.util.UUID;

import com.reservex.db.ShortTransactions;
import com.reservex.reservation.HoldHttpFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = {"reservex.delivery.enabled=false", "reservex.expiry.enabled=false",
        "reservex.simulator.scenario=TIMEOUT"})
class AdminRecoveryIT extends HoldHttpFixture {
    @Autowired DeliveryQueue queue;
    @Autowired ShortTransactions tx;
    @Autowired SimulatorLedger ledger;
    @Autowired RefundDispatch refunds;
    @Autowired PaymentDispatch dispatch;
    private Session admin;
    private Session buyer;
    private UUID order;
    private UUID payment;
    private String reconcile;
    private final Map<String, Object> intent = Map.of("confirm", true, "reason", "Reviewed simulator reference");

    @BeforeEach
    void lostReply() throws Exception {
        var email = "admin@demo.reservex.test";
        admin = login(db.queryForObject("SELECT id FROM users WHERE email=?", UUID.class, email), email);
        buyer = buyer();
        order = timedHold(buyer, 90000, seat("A5"), seat("A6"));
        var receipt = send(buyer, "POST", "/payments", Map.of("orderId", order), "attempt").expect(202);
        payment = UUID.fromString(receipt.get("paymentId").asString());
        reconcile = "/admin/payments/" + payment + "/reconcile";
        assertEquals("HELD", status(order));
    }

    private JsonNode get(String path) throws Exception {
        return send(admin, "GET", "/admin/" + path, null, null).expect(200);
    }

    private void recover() throws Exception {
        var accepted = send(admin, "POST", reconcile, intent, "recover-" + payment).expect(202);
        assertEquals(payment.toString(), accepted.get("id").asString());
        assertEquals("ACCEPTED", accepted.get("status").asString());
        assertEquals(accepted, send(admin, "POST", reconcile, intent, "recover-" + payment).expect(202));
        dispatch.drain(false);
        assertEquals("CONFIRMED", status(order));
        assertEquals(accepted, send(admin, "POST", reconcile, intent, "recover-" + payment).expect(202));
        send(admin, "POST", reconcile, intent, "again").expect(409);
        assertEquals(1, db.queryForObject("SELECT count(*) FROM audit_log WHERE entity_id=? AND actor_id=?",
                Integer.class, payment, admin.user()));
    }

    @Test
    void reconcileChecksRoleIntentKeyAndStoredTruth() throws Exception {
        send(buyer, "POST", reconcile, intent, "key").expect(403);
        send(new Session(admin.user(), admin.cookie(), null), "POST", reconcile, intent, "key").expect(403);
        send(admin, "POST", reconcile, intent, null).expect(400);
        send(admin, "POST", reconcile, Map.of("confirm", true, "reason", " "), "key").expect(400);
        send(admin, "POST", reconcile, Map.of("confirm", false, "reason", "test"), "key").expect(422);
        send(admin, "POST", reconcile, Map.of("confirm", true, "reason", "test", "outcome", "SUCCEEDED"), "key").expect(400);
        assertTrue(get("payments?reference=" + payment + "&status=REVIEW").get("items").get(0).get("canReconcile").asBoolean());
        recover();
        send(admin, "POST", reconcile, Map.of("confirm", true, "reason", "Changed"), "recover-" + payment).expect(409);
        assertEquals(0, get("payments?reference=" + payment + "&status=REVIEW").get("items").size());
        assertEquals(2, db.queryForObject("""
                SELECT count(*) FROM tickets t JOIN order_seats a ON a.id=t.order_seat_id WHERE a.order_id=?
                """, Integer.class, order));
    }

    @Test
    void recoveryUsesNextKeyOnlyAfterFinalRefusal() throws Exception {
        recover();
        var row = send(buyer, "POST", "/bookings/" + order + "/cancel", Map.of("confirm", true), "c").expect(200);
        var id = UUID.fromString(row.get("refundId").asString());
        var path = "/admin/refunds/" + id + "/retry";
        send(admin, "POST", path, intent, "early").expect(409);
        var env = new MockEnvironment().withProperty("reservex.simulator.refund-scenario", "FAILURE");
        env.setActiveProfiles("local");
        var failure = new RefundDispatch(db, tx, queue, ledger, env);
        for (int n = 0; n < 5; n++) {
            db.update("UPDATE outbox_events SET available_at=now() WHERE aggregate_id=?", id);
            failure.process(queue.claimRefund(id).orElseThrow());
        }
        assertTrue(get("payments?reference=" + order).get("items").get(0).get("canRetry").asBoolean());
        send(buyer, "POST", path, intent, "retry").expect(403);
        var reply = send(admin, "POST", path, intent, "retry").expect(202);
        refunds.process(queue.claimRefund(id).orElseThrow());
        assertEquals(reply, send(admin, "POST", path, intent, "retry").expect(202));
        send(admin, "POST", path, intent, "again").expect(409);
        assertEquals("SUCCEEDED", db.queryForObject("SELECT status FROM refunds WHERE id=?", String.class, id));
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM simulator_operations WHERE starts_with(operation_key, ?)
                    AND outcome='SUCCEEDED'
                """, Integer.class, "refund/" + payment + "/"));
        assertEquals(6, db.queryForObject("SELECT attempts FROM refunds WHERE id=?", Integer.class, id));
        assertEquals("CANCELLED", status(order));
        assertEquals(0, live(seat("A6")));
    }

    @Test
    void deadDeliveryWithLostReplyReusesTheRecordedPayout() throws Exception {
        recover();
        var row = send(buyer, "POST", "/bookings/" + order + "/cancel", Map.of("confirm", true), "c").expect(200);
        var refund = UUID.fromString(row.get("refundId").asString());
        var claim = queue.claimRefund(refund).orElseThrow();
        var attempt = refunds.prepare(claim);
        ledger.submit(attempt.command(), SimulatorLedger.Scenario.SUCCESS);
        db.update("UPDATE outbox_events SET attempts=4 WHERE id=?", claim.event());
        assertTrue(queue.finish(claim, "LOST_REPLY"));
        var path = "/admin/refunds/" + refund + "/retry";
        send(admin, "POST", path, intent, "lost").expect(202);
        refunds.process(queue.claimRefund(refund).orElseThrow());
        assertEquals(1, db.queryForObject("SELECT attempts FROM refunds WHERE id=? AND status='SUCCEEDED'",
                Integer.class, refund));
        assertEquals(1, db.queryForObject("SELECT count(*) FROM simulator_operations WHERE starts_with(operation_key, ?)",
                Integer.class, "refund/" + payment + "/"));
        assertEquals(1, db.queryForObject("""
                SELECT count(*) FROM notifications WHERE recipient_id=? AND order_id=? AND kind='REFUND_SUCCEEDED'
                """, Integer.class, buyer.user(), order));
        System.out.println("M6 recovery verified a recorded payout after lost delivery without a new attempt");
    }

    @Test
    void readsArePrivateSearchableAndRedacted() throws Exception {
        for (String path : new String[]{"dashboard","health","audit","payments","bookings","bookings/" + order,"shows"}) {
            send(null, "GET", "/admin/" + path, null, null).expect(401);
            send(buyer, "GET", "/admin/" + path, null, null).expect(403);
            var data = get(path).toString();
            assertFalse(data.matches("(?is).*(credential|token_digest|qrPng|provider_ref|password|@).*"));
        }
        get("shows?q=Midnight&limit=1");
        var first = get("bookings?limit=1");
        assertEquals(1, first.get("items").size());
        assertEquals(1, get("bookings?reference=" + order + "&status=HELD").get("items").size());
        send(admin,"GET","/admin/audit?date=bad",null,null).expect(400);
        send(admin,"GET","/admin/bookings?cursor=bad",null,null).expect(400);
        recover();
        assertTrue(get("bookings/" + order).get("timeline").size() >= 4);
        assertTrue(get("audit?action=RECONCILE_PAYMENT").get("items").size() > 0);
    }
}
