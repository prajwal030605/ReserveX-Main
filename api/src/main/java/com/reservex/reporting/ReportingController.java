package com.reservex.reporting;

import java.security.Principal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ReportingController {
    record Report(UUID showId, String title, String venueName, String timezone, Instant startsAt,
                  String showStatus, Instant asOf, LocalDate from, LocalDate to, int capacity,
                  int bookedSeats, int heldSeats, int usedTickets, long bookedPaise, long grossPaise,
                  long refundedPaise, long netPaise, long pendingRefundPaise, int pendingRefundCount,
                  String currency) {}

    private final Accounts accounts;
    private final ShowReports reports;

    ReportingController(Accounts accounts, ShowReports reports) {
        this.accounts = accounts;
        this.reports = reports;
    }

    @GetMapping("/api/v1/organizer/shows/{id}/analytics")
    Report analytics(Principal principal, @PathVariable UUID id,
                     @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        var owner = accounts.requireOrganizer(principal.getName());
        if (from == null && to == null) return reports.read(owner, id, null, null);
        var start = day(from);
        var end = day(to);
        if (start.isAfter(end)) throw invalidRange();
        return reports.read(owner, id, start, end);
    }

    private LocalDate day(String value) {
        if (value == null || !value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || value.startsWith("0000")) {
            throw invalidRange();
        }
        try {
            return LocalDate.parse(value);
        } catch (java.time.format.DateTimeParseException invalid) {
            throw invalidRange();
        }
    }

    private ApiFailure invalidRange() {
        return new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_RANGE",
                "Choose a start and end date in YYYY-MM-DD order, or clear both dates.");
    }
}
