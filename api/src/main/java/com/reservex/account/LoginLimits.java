package com.reservex.account;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import com.reservex.http.ApiFailure;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

// A small single-instance limit. Reserve an attempt before the password check.
@Component
class LoginLimits {
    private record Window(Instant until, int attempts) {}
    private final Map<String, Window> windows = new HashMap<>();
    private final int ipLimit;

    LoginLimits(@Value("${reservex.login.ip-limit:60}") int ipLimit) {
        this.ipLimit = ipLimit;
    }

    synchronized void attempt(String email, String address) {
        Instant now = Instant.now();
        windows.values().removeIf(window -> !window.until().isAfter(now));
        count("ip:" + address, ipLimit, now);
        count("email:" + email, 5, now);
    }

    private void count(String key, int limit, Instant now) {
        Window window = windows.getOrDefault(key, new Window(now.plusSeconds(60), 0));
        if (window.attempts() >= limit || windows.size() >= 4096) {
            throw new ApiFailure(HttpStatus.TOO_MANY_REQUESTS, "LOGIN_LIMIT",
                    "Too many attempts. Wait one minute and try again.");
        }
        windows.put(key, new Window(window.until(), window.attempts() + 1));
    }

    synchronized void success(String email) {
        windows.remove("email:" + email);
    }
}
