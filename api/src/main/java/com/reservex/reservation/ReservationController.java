package com.reservex.reservation;

import java.net.URI;
import java.security.Principal;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class ReservationController {
    record Request(@NotNull UUID showId, @NotNull List<@NotNull UUID> showSeatIds) {}

    private final Accounts accounts;
    private final Reservations reservations;
    private final ReservationViews views;
    private final HoldLimits limits;

    ReservationController(Accounts accounts, Reservations reservations, ReservationViews views, HoldLimits limits) {
        this.accounts = accounts;
        this.reservations = reservations;
        this.views = views;
        this.limits = limits;
    }

    @GetMapping("/shows/{id}/seats")
    ReservationViews.Inventory seats(@PathVariable UUID id) {
        return views.inventory(id);
    }

    @PostMapping("/reservations")
    ResponseEntity<Hold> hold(Principal principal,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody Request request) {
        var customer = accounts.requireCustomer(principal.getName());
        limits.attempt(customer);
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_KEY", "Send one Idempotency-Key for this request.");
        }
        var seats = request.showSeatIds();
        if (seats.isEmpty() || seats.size() > 6 || new HashSet<>(seats).size() != seats.size()) {
            throw new ApiFailure(HttpStatus.UNPROCESSABLE_CONTENT, "INVALID_GROUP", "Choose 1 to 6 different seats.");
        }
        var hold = reservations.create(customer, key, request.showId(), seats);
        return ResponseEntity.created(URI.create("/api/v1/reservations/" + hold.orderId())).body(hold);
    }

    @GetMapping("/me/holds")
    Page<Hold> active(Principal principal, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return views.active(accounts.requireCustomer(principal.getName()), cursor, limit);
    }

    @GetMapping("/reservations/{id}")
    Hold read(Principal principal, @PathVariable UUID id) {
        return views.one(accounts.requireCustomer(principal.getName()), id);
    }

    @DeleteMapping("/reservations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void release(Principal principal, @PathVariable UUID id) {
        reservations.release(accounts.requireCustomer(principal.getName()), id);
    }
}
