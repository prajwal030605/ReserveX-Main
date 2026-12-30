package com.reservex.ticket;

import java.security.Principal;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.ApiFailure;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizer/shows/{id}")
class EntryController {
    record Code(@NotNull @Pattern(regexp = "[A-Za-z0-9_-]{43}") String credential,
                @Pattern(regexp = "T-[a-f0-9-]{36}") String ticketRef) {
        @Override public String toString() { return "Code[redacted]"; }
    }

    private record Window(Instant end, int attempts) {}
    private final Map<UUID, Window> windows = new HashMap<>();
    private final Accounts accounts;
    private final Admissions admissions;

    EntryController(Accounts accounts, Admissions admissions) {
        this.accounts = accounts;
        this.admissions = admissions;
    }

    @GetMapping("/entry")
    Admissions.Entry entry(Principal principal, @PathVariable UUID id) {
        return admissions.entry(accounts.requireOrganizer(principal.getName()), id, false);
    }

    @PostMapping("/check-ins")
    Admissions.Receipt scan(Principal principal, @PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody Code input) {
        var owner = accounts.requireOrganizer(principal.getName());
        limit(owner);
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_KEY", "Send one Idempotency-Key for this scan.");
        }
        return admissions.scan(owner, id, TicketIssuer.digest(key), input.credential(), input.ticketRef());
    }

    private synchronized void limit(UUID owner) {
        var now = Instant.now();
        windows.values().removeIf(window -> !window.end().isAfter(now));
        var current = windows.getOrDefault(owner, new Window(now.plusSeconds(60), 0));
        if (current.attempts() >= 120 || (windows.size() >= 4096 && !windows.containsKey(owner))) {
            throw new ApiFailure(HttpStatus.TOO_MANY_REQUESTS, "ENTRY_LIMIT", "Wait a minute before scanning again.");
        }
        windows.put(owner, new Window(current.end(), current.attempts() + 1));
    }
}
