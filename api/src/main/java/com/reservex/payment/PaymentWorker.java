package com.reservex.payment;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "reservex.delivery.enabled", havingValue = "true", matchIfMissing = true)
class PaymentWorker {
    private static final Logger log = LoggerFactory.getLogger(PaymentWorker.class);
    private final PaymentDispatch dispatch;
    private final RefundDispatch refunds;

    PaymentWorker(PaymentDispatch dispatch, RefundDispatch refunds) {
        this.dispatch = dispatch;
        this.refunds = refunds;
    }

    @EventListener(ApplicationReadyEvent.class)
    void recover() {
        run(true);
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 1000)
    void tick() {
        run(false);
    }

    private void run(boolean startup) {
        try {
            dispatch.drain(startup);
        } catch (RuntimeException failure) {
            log.warn("Payment worker deferred type={}", failure.getClass().getSimpleName());
        }
        try {
            refunds.drain();
        } catch (RuntimeException failure) {
            log.warn("Refund worker deferred type={}", failure.getClass().getSimpleName());
        }
    }
}
