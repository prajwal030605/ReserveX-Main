package com.reservex.payment;

import com.reservex.http.ApiFailure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;

// Only the local provider advances delayed scenarios. It never replays missed notifications.
@Component
@Profile("local")
@EnableScheduling
class SimulatorClock {
    private static final Logger log = LoggerFactory.getLogger(SimulatorClock.class);
    private final SimulatorLedger provider;
    private final PaymentDispatch dispatch;

    SimulatorClock(SimulatorLedger provider, PaymentDispatch dispatch) {
        this.provider = provider;
        this.dispatch = dispatch;
    }

    @Scheduled(fixedDelay = 1000)
    void tick() {
        try {
            for (var entry : provider.settleDue()) {
                try {
                    dispatch.deliver(entry);
                } catch (DataAccessException | TransactionException | ApiFailure failure) {
                    log.warn("Simulator result saved but callback unavailable.");
                }
            }
        } catch (DataAccessException | TransactionException | ApiFailure failure) {
            log.warn("Simulator clock temporarily unavailable.");
        }
    }
}
