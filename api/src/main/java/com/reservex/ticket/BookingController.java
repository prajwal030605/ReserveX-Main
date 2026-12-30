package com.reservex.ticket;

import java.security.Principal;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.Page;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class BookingController {
    private final Accounts accounts;
    private final Bookings bookings;
    private final CustomerTickets tickets;

    BookingController(Accounts accounts, Bookings bookings, CustomerTickets tickets) {
        this.accounts = accounts;
        this.bookings = bookings;
        this.tickets = tickets;
    }

    @GetMapping("/bookings")
    Page<Bookings.Booking> history(Principal principal, @RequestParam(defaultValue = "ALL") String filter,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        return bookings.history(accounts.requireCustomer(principal.getName()), filter, cursor, limit);
    }

    @GetMapping("/bookings/{id}")
    Bookings.Booking one(Principal principal, @PathVariable UUID id) {
        return bookings.one(accounts.requireCustomer(principal.getName()), id);
    }

    @GetMapping("/bookings/{id}/tickets")
    ResponseEntity<CustomerTickets.Collection> tickets(Principal principal, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(tickets.read(accounts.requireCustomer(principal.getName()), id));
    }

    @GetMapping(value = "/tickets/{id}/print", produces = MediaType.TEXT_HTML_VALUE)
    ResponseEntity<String> print(Principal principal, @PathVariable UUID id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Content-Security-Policy", "default-src 'none'; img-src data:; style-src 'unsafe-inline'; frame-ancestors 'none'")
                .header("Referrer-Policy", "no-referrer")
                .body(tickets.print(accounts.requireCustomer(principal.getName()), id));
    }
}
