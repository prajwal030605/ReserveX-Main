package com.reservex.reservation;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class HoldLimits {
    private record Window(Instant until, int attempts) {}
    private final Map<UUID, Window> windows = new HashMap<>();

    // Account scoped so that buyers sharing a campus network do not consume each other's quota.
    synchronized void attempt(UUID customer) {
        Instant now = Instant.now();
        windows.values().removeIf(window -> !window.until().isAfter(now));
        var current = windows.getOrDefault(customer, new Window(now.plusSeconds(60), 0));
        if (current.attempts() >= 30 || (windows.size() >= 4096 && !windows.containsKey(customer))) {
            throw new ApiFailure(HttpStatus.TOO_MANY_REQUESTS, "HOLD_LIMIT",
                    "Too many hold requests. Wait one minute and try again.");
        }
        windows.put(customer, new Window(current.until(), current.attempts() + 1));
    }
}
