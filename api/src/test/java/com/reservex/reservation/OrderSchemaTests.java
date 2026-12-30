package com.reservex.reservation;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.*;

@Transactional
class OrderSchemaTests extends ReservationFixture {
    @Test
    void onlyOneLiveAllocationPerShowSeat() {
        var first = hold(alice, tonight);
        var second = hold(bob, tonight);
        allocate(first, tonight, a5);
        rejected("23505", () -> allocate(second, tonight, a5));
    }

    @Test
    void samePhysicalSeatAndBuyerCanHaveIndependentNights() {
        var order = hold(alice, tonight);
        allocate(order, tonight, a5);
        allocate(hold(alice, tomorrow), tomorrow, nextA5);
        assertEquals(2, db.queryForObject("""
                SELECT count(*) FROM orders o JOIN order_seats a ON a.order_id = o.id
                WHERE o.customer_id = ? AND o.status = 'HELD' AND o.currency = 'INR'
                    AND o.expires_at - o.created_at = interval '5 minutes'
                    AND o.total_paise = a.price_paise AND a.released_at IS NULL
                """, Integer.class, alice));
        rejected("23505", () -> hold(alice, tonight));
    }

    @Test
    void cannotUseAnOfferFromAnotherShow() {
        var order = hold(alice, tonight);
        rejected("23503", () -> allocate(order, tonight, nextA5));
    }

    @Test
    void cannotUseAnOrderFromAnotherShow() {
        var order = hold(alice, tonight);
        rejected("23503", () -> allocate(order, tomorrow, nextA5));
    }

    @ParameterizedTest
    @ValueSource(strings = {"expires_at = expires_at + interval '1 second'", "total_paise = 1",
            "customer_id = gen_random_uuid()", "created_at = now()"})
    void applicationCannotMoveADeadlineOrRewriteTheOrder(String edit) {
        var order = hold(alice, tonight);
        rejected("42501", () -> db.update("UPDATE orders SET " + edit + " WHERE id = ?", order));
    }

    @ParameterizedTest
    @ValueSource(strings = {"price_paise = 1", "seat_label = 'A6'", "section_name = 'Other'",
            "show_seat_id = gen_random_uuid()"})
    void applicationCannotRewriteTheReceipt(String edit) {
        var allocation = allocate(hold(alice, tonight), tonight, a5);
        rejected("42501", () -> db.update("UPDATE order_seats SET " + edit + " WHERE id = ?", allocation));
    }

    @ParameterizedTest
    @CsvSource({"0, INR, 5", "-1, INR, 5", "1, USD, 5", "499900, INR, 6"})
    void rejectsInvalidPriceCurrencyOrWindow(long amount, String currency, int minutes) {
        rejected("23514", () -> db.update("""
                INSERT INTO orders (customer_id, show_id, total_paise, currency, expires_at)
                VALUES (?, ?, ?, ?, statement_timestamp() + ? * interval '1 minute')
                """, alice, tonight, amount, currency, minutes));
    }

    @ParameterizedTest
    @CsvSource({"0, A5, Platinum", "499900, '', Platinum", "499900, A5, ''"})
    void requiresPositivePriceAndBothLabels(long amount, String label, String section) {
        var order = hold(alice, tonight);
        rejected("23514", () -> db.update("""
                INSERT INTO order_seats (order_id, show_id, show_seat_id, price_paise, seat_label, section_name)
                VALUES (?, ?, ?, ?, ?, ?)
                """, order, tonight, a5, amount, label, section));
    }

    @Test
    void cannotBypassAHoldByInsertingAConfirmedOrder() {
        rejected("23514", () -> db.update("""
                INSERT INTO orders (customer_id, show_id, total_paise, status, booking_ref, confirmed_at)
                VALUES (?, ?, 499900, 'CONFIRMED', ?, statement_timestamp())
                """, alice, tonight, UUID.randomUUID().toString()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"orders", "order_seats"})
    void runtimeCannotDeleteOrderHistory(String table) {
        allocate(hold(alice, tonight), tonight, a5);
        rejected("42501", () -> db.update("DELETE FROM " + table + " WHERE show_id = ?", tonight));
    }

    @ParameterizedTest
    @ValueSource(strings = {"status = 'RELEASED'", "status = 'UNKNOWN'", "booking_ref = 'EARLY'",
            "status = 'CONFIRMED'", "status = 'CONFIRMED', booking_ref = 'DEMO', confirmed_at = expires_at",
            "status = 'EXPIRED', closed_at = statement_timestamp(), close_reason = 'Too early'"})
    void requiresConsistentOrderState(String change) {
        var order = hold(alice, tonight);
        rejected("23514", () -> db.update("UPDATE orders SET " + change + " WHERE id = ?", order));
    }

    private void confirm(UUID id, String reference) {
        db.update("""
                UPDATE orders SET status = 'CONFIRMED', booking_ref = ?, confirmed_at = clock_timestamp()
                WHERE id = ?
                """, reference, id);
    }

    @Test
    void bookingReferenceStaysUniqueAfterCancellation() {
        String ref = UUID.randomUUID().toString();
        var id = hold(alice, tonight);
        confirm(id, ref);
        db.update("""
                UPDATE orders SET status = 'CANCELLED', closed_at = clock_timestamp(), close_reason = 'Test'
                WHERE id = ?
                """, id);
        var other = hold(alice, tonight);
        rejected("23505", () -> confirm(other, ref));
    }

    @Test
    void confirmationDoesNotReleaseAnAllocation() {
        var id = hold(alice, tonight);
        allocate(id, tonight, a5);
        confirm(id, UUID.randomUUID().toString());
        var second = hold(bob, tonight);
        rejected("23505", () -> allocate(second, tonight, a5));
    }

    private UUID overdueHold() {
        return db.queryForObject("""
                INSERT INTO orders (customer_id, show_id, total_paise, created_at, expires_at)
                VALUES (?, ?, 499900, now() - interval '6 minutes', now() - interval '1 minute') RETURNING id
                """, UUID.class, alice, tonight);
    }

    @Test
    void elapsedTimeAloneDoesNotFreeTheUniqueSlot() {
        allocate(overdueHold(), tonight, a5);
        var second = hold(bob, tonight);
        rejected("23505", () -> allocate(second, tonight, a5));
    }

    @Test
    void cannotReopenAnExpiredOrder() {
        var id = overdueHold();
        db.update("""
                UPDATE orders SET status = 'EXPIRED', closed_at = now(), close_reason = 'Deadline' WHERE id = ?
                """, id);
        rejected("23514", () -> db.update("""
                UPDATE orders SET status = 'HELD', closed_at = NULL, close_reason = NULL WHERE id = ?
                """, id));
    }

    @ParameterizedTest
    @ValueSource(strings = {"NULL", "released_at + interval '1 second'"})
    void cannotEraseOrChangeARelease(String replacement) {
        var allocation = allocate(hold(alice, tonight), tonight, a5);
        db.update("UPDATE order_seats SET released_at = clock_timestamp() WHERE id = ?", allocation);
        rejected("23514", () -> db.update(
                "UPDATE order_seats SET released_at = " + replacement + " WHERE id = ?", allocation));
    }

    @Test
    void releaseCannotBeReusedWithinTheSameOrder() {
        var order = hold(alice, tonight);
        var allocation = allocate(order, tonight, a5);
        db.update("UPDATE order_seats SET released_at = clock_timestamp() WHERE id = ?", allocation);
        rejected("23505", () -> allocate(order, tonight, a5));
    }
}
