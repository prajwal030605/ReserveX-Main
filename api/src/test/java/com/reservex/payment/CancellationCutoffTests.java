package com.reservex.payment;

import java.time.Instant;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CancellationCutoffTests {
    @Test
    void finalMicrosecondIsInclusive() {
        var cutoff = Instant.parse("2027-03-20T14:00:00Z").minusSeconds(86400);
        assertTrue(Cancellations.withinCutoff(cutoff.minusNanos(1000), cutoff));
        assertTrue(Cancellations.withinCutoff(cutoff, cutoff));
        assertFalse(Cancellations.withinCutoff(cutoff.plusNanos(1000), cutoff));
    }
}
