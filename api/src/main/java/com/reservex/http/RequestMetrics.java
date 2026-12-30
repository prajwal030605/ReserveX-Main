package com.reservex.http;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestMetrics extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RequestMetrics.class);
    private static final String HEADER = "X-Request-Id";
    private final MeterRegistry registry;

    RequestMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public static UUID requestId(HttpServletResponse response) {
        String id = response.getHeader(HEADER);
        return id == null ? UUID.randomUUID() : UUID.fromString(id);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/v1/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var id = UUID.randomUUID();
        response.setHeader(HEADER, id.toString());
        long start = System.nanoTime();
        int status = 500;
        try {
            chain.doFilter(request, response);
            status = response.getStatus();
        } finally {
            long duration = System.nanoTime() - start;
            String module = module(request.getRequestURI());
            String outcome = status >= 500 ? "fault" : status == 409 ? "conflict"
                    : status >= 400 ? "rejected" : "success";
            registry.timer("reservex.api.duration", "module", module, "outcome", outcome,
                    "status", Integer.toString(status)).record(duration, TimeUnit.NANOSECONDS);
            log.info("requestId={} module={} status={} outcome={} elapsedMicros={}",
                    id, module, status, outcome, duration / 1000);
        }
    }

    // No user input, raw paths, resource IDs or query parameters in labels or log fields.
    private static String module(String path) {
        return switch (path.substring("/api/v1/".length()).split("/", 2)[0]) {
            case "health" -> "health";
            case "auth", "me" -> "account";
            case "events" -> "catalog";
            case "shows", "reservations" -> "reservation";
            case "payments", "bookings" -> "payment";
            case "tickets" -> "ticket";
            case "organizer" -> "organizer";
            case "admin", "notifications" -> "operations";
            default -> "other";
        };
    }
}
