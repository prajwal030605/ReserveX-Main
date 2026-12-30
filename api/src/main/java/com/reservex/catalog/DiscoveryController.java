package com.reservex.catalog;

import java.time.LocalDate;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/events")
class DiscoveryController {
    private final Discovery discovery;

    DiscoveryController(Discovery discovery) {
        this.discovery = discovery;
    }

    @GetMapping
    Discovery.Results search(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String city,
            @RequestParam(defaultValue = "") String category, @RequestParam(required = false) LocalDate date,
            @RequestParam(required = false) Long minPaise, @RequestParam(required = false) Long maxPaise,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        if (q.length() > 150 || city.length() > 100 || q.contains("\0") || city.contains("\0")
                || (!category.isEmpty() && !category.matches("CONCERT|COMEDY|SPORTS|COLLEGE_FEST|WORKSHOP|THEATRE"))
                || (date != null && (date.getYear() < 1 || date.getYear() > 9999))
                || (minPaise != null && minPaise < 0) || (maxPaise != null && maxPaise < 0)
                || (minPaise != null && maxPaise != null && minPaise > maxPaise)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_FILTER", "Check the search, date and price range.");
        }
        if (limit < 1 || limit > 100) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_LIMIT", "Choose a limit between 1 and 100.");
        }
        var filters = new Discovery.Filters(q.strip(), city.strip(), category, date, minPaise, maxPaise);
        return discovery.search(filters, cursor, limit);
    }

    @GetMapping("/{id}")
    Discovery.Detail event(@PathVariable UUID id) {
        return discovery.event(id);
    }
}
