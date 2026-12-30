package com.reservex.reservation;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = "reservex.expiry.delay-ms=100")
@Timeout(30)
class ExpiryWorkerIT extends HoldHttpFixture {
    @Test
    void schedulerReleasesIdleGroupsAndLeavesCurrentHoldsAlone() throws Exception {
        var buyer = buyer();
        var second = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        var a7 = seat("A7");
        var active = timedHold(second, 120000, a7);
        var idle = timedHold(buyer, -1, a5, a6);
        awaitExpired(idle);
        assertEquals(0, live(a5));
        assertEquals(0, live(a6));
        assertEquals(1, expiredEvents(idle));
        assertEquals("HELD", status(active));
        assertEquals(1, live(a7));
        assertEquals(0, expiredEvents(active));
    }

    private void awaitExpired(UUID id) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline && status(id).equals("HELD")) Thread.sleep(25);
        assertEquals("EXPIRED", status(id));
    }

    @Test
    void lockedGroupDoesNotPreventCleanupAndIsRetriedLater() throws Exception {
        var first = buyer();
        var second = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        var locked = timedHold(first, 1000, a5);
        try (var gate = block(a5)) {
            waitForLocks(gate, 1);
            var other = timedHold(second, -5000, a6);
            awaitExpired(other);
            assertEquals("HELD", status(locked));
            assertEquals(0, expiredEvents(locked));
            assertEquals(1, expiredEvents(other));
            gate.commit();
        }
        awaitExpired(locked);
        assertEquals(1, expiredEvents(locked));
    }
}
