package com.reservex.monitoring;

import java.util.function.Supplier;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class BookingMetrics {
    private final Counter won;
    private final Counter expired;
    private final Counter conflicts;
    private final Counter reconciled;
    private final Timer seatLock;

    BookingMetrics(MeterRegistry registry) {
        won = registry.counter("reservex.holds.won");
        expired = registry.counter("reservex.holds.expired");
        conflicts = registry.counter("reservex.seat.conflicts");
        reconciled = registry.counter("reservex.payments.reconciled");
        seatLock = registry.timer("reservex.seat.lock");
    }

    public <T> T timeSeatLock(Supplier<T> query) {
        return seatLock.record(query);
    }

    public void won() { afterCommit(won, 1); }
    public void expired() { afterCommit(expired, 1); }
    public void conflict() { afterCommit(conflicts, 1); }
    public void reconciled(int count) { afterCommit(reconciled, count); }

    // Retries and rolled-back transactions must not inflate the business counters.
    private void afterCommit(Counter counter, int count) {
        if (count == 0) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                counter.increment(count);
            }
        });
    }
}
