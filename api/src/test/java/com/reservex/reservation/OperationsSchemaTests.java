package com.reservex.reservation;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@Transactional
class OperationsSchemaTests extends ReservationFixture {
    private final String key = UUID.randomUUID().toString();

    private UUID claim(UUID user, String operation, String fingerprint) {
        return db.queryForObject("""
                INSERT INTO idempotency_keys (user_id, operation, client_key, request_fingerprint)
                VALUES (?, ?, ?, ?) RETURNING id
                """, UUID.class, user, operation, key, fingerprint);
    }

    private UUID enqueue(UUID order) {
        return db.queryForObject("""
                INSERT INTO outbox_events (topic, aggregate_id, dedupe_key, payload)
                VALUES ('HOLD_CREATED', ?, ?, jsonb_build_object('schemaVersion', 1, 'aggregateId', ?::uuid))
                RETURNING id
                """, UUID.class, order, key, order);
    }

    @ParameterizedTest
    @ValueSource(strings = {"same", "different"})
    void clientKeyIsScopedByUserAndOperationEvenWhenTheRequestChanges(String fingerprint) {
        claim(alice, "HOLD", "same");
        claim(bob, "HOLD", "same");
        claim(alice, "RELEASE", "same");
        rejected("23505", () -> claim(alice, "HOLD", fingerprint));
    }

    @Test
    void orderAllocationResultAndEventRollBackTogether() {
        db.execute("SAVEPOINT before_hold");
        var request = claim(alice, "HOLD", "night-one-a5");
        var order = hold(alice, tonight);
        var allocation = allocate(order, tonight, a5);
        var work = enqueue(order);
        assertEquals(1, db.update("""
                UPDATE idempotency_keys SET resource_id = ?, response_code = 201,
                    safe_result = jsonb_build_object('orderId', ?::uuid)
                WHERE id = ? AND retain_until >= created_at + interval '24 hours'
                """, order, order, request));
        db.execute("ROLLBACK TO SAVEPOINT before_hold");
        assertEquals(0, db.queryForObject("""
                SELECT (SELECT count(*) FROM idempotency_keys WHERE id = ?)
                     + (SELECT count(*) FROM orders WHERE id = ?)
                     + (SELECT count(*) FROM order_seats WHERE id = ?)
                     + (SELECT count(*) FROM outbox_events WHERE id = ?)
                """, Integer.class, request, order, allocation, work));
    }

    @Test
    void requestMustRemainAvailableForAtLeastADay() {
        rejected("23514", () -> db.update("""
                INSERT INTO idempotency_keys (user_id, operation, client_key, request_fingerprint, retain_until)
                VALUES (?, 'HOLD', ?, 'a5', statement_timestamp() + interval '23 hours')
                """, alice, key));
    }

    @ParameterizedTest
    @ValueSource(strings = {"response_code = 201", "safe_result = '{}'::jsonb",
            "response_code = 201, safe_result = '[]'::jsonb", "response_code = 700, safe_result = '{}'::jsonb"})
    void rejectsIncompleteOrInvalidReplayResults(String edit) {
        var request = claim(alice, "HOLD", "a5");
        rejected("23514", () -> db.update("UPDATE idempotency_keys SET " + edit + " WHERE id = ?", request));
    }

    @Test
    void completedResultCannotBeReplaced() {
        var request = claim(alice, "HOLD", "a5");
        db.update("UPDATE idempotency_keys SET response_code = 409, safe_result = '{}' WHERE id = ?", request);
        rejected("23514", () -> db.update("UPDATE idempotency_keys SET response_code = 200 WHERE id = ?", request));
    }

    @Test
    void dueWorkCanBeClaimedReclaimedAndCompletedWithoutEnqueuingTwice() {
        var order = hold(alice, tonight);
        var work = enqueue(order);
        assertEquals(1, db.update("""
                UPDATE outbox_events SET status = 'RUNNING', lease_owner = 'one', attempts = attempts + 1,
                    lease_until = clock_timestamp() - interval '1 second'
                WHERE id = ? AND status = 'READY' AND available_at <= clock_timestamp()
                """, work));
        assertEquals(1, db.update("""
                UPDATE outbox_events SET lease_owner = 'two', attempts = attempts + 1,
                    lease_until = clock_timestamp() + interval '1 minute'
                WHERE id = ? AND status = 'RUNNING' AND lease_until <= clock_timestamp()
                """, work));
        assertEquals(1, db.update("""
                UPDATE outbox_events SET status = 'DONE', processed_at = clock_timestamp(),
                    lease_owner = NULL, lease_until = NULL
                WHERE id = ? AND lease_owner = 'two' AND attempts = 2
                """, work));
        rejected("23505", () -> enqueue(order));
    }

    @ParameterizedTest
    @ValueSource(strings = {"status = 'RUNNING'", "status = 'RUNNING', lease_owner = 'one'",
            "status = 'DONE'", "status = 'INVALID'", "attempts = -1", "lease_until = now()",
            "lease_owner = 'one'", "processed_at = now()"})
    void rejectsBrokenWorkStates(String edit) {
        var work = enqueue(hold(alice, tonight));
        rejected("23514", () -> db.update("UPDATE outbox_events SET " + edit + " WHERE id = ?", work));
    }

    @ParameterizedTest
    @ValueSource(strings = {"'{}'::jsonb", "jsonb_build_object('schemaVersion', 1, 'aggregateId', gen_random_uuid())",
            "jsonb_build_object('schemaVersion', 1, 'aggregateId', id, 'extra', 'unneeded')",
            "jsonb_build_object('schemaVersion', 0, 'aggregateId', id)"})
    void onlyVersionedReferencesCanEnterTheQueue(String payload) {
        rejected("23514", () -> db.update("""
                INSERT INTO outbox_events (topic, aggregate_id, dedupe_key, payload)
                SELECT 'HOLD_CREATED', id, ?,
                """ + payload + " FROM orders WHERE id = ?", key, hold(alice, tonight)));
    }

    @Test
    void recipientGetsOneNoticePerEffect() {
        var order = hold(alice, tonight);
        var work = enqueue(order);
        String insert = """
                INSERT INTO notifications (recipient_id, source_event_id, kind, order_id, message)
                VALUES (?, ?, 'HOLD', ?, 'Seat reserved') RETURNING id
                """;
        var notice = db.queryForObject(insert, UUID.class, alice, work, order);
        assertEquals(1, db.update("UPDATE notifications SET read_at = clock_timestamp() WHERE id = ?", notice));
        rejected("23505", () -> db.queryForObject(insert, UUID.class, alice, work, order));
    }

    @ParameterizedTest
    @ValueSource(strings = {"DELETE FROM audit_log", "UPDATE audit_log SET reason = 'Edited'"})
    void systemAndHumanAuditEntriesAreAppendOnly(String edit) {
        var order = hold(alice, tonight);
        assertEquals(2, db.update("""
                INSERT INTO audit_log (actor_id, action, entity_type, entity_id, request_id, safe_details)
                VALUES (?, 'HOLD', 'ORDER', ?, gen_random_uuid(), '{}'),
                       (NULL, 'CHECK', 'ORDER', ?, gen_random_uuid(), '{}')
                """, alice, order, order));
        assertEquals(1, db.queryForObject(
                "SELECT count(*) FROM audit_log WHERE entity_id = ? AND actor_id IS NULL", Integer.class, order));
        rejected("42501", () -> db.update(edit + " WHERE entity_id = ?", order));
    }
}
