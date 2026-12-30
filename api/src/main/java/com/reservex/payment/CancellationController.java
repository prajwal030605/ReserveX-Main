package com.reservex.payment;

import java.security.Principal;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.ApiFailure;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
class CancellationController {
    record Request(JsonNode confirm) {}

    private final Accounts accounts;
    private final Cancellations cancellations;

    CancellationController(Accounts accounts, Cancellations cancellations) {
        this.accounts = accounts;
        this.cancellations = cancellations;
    }

    @PostMapping("/api/v1/bookings/{id}/cancel")
    Cancellations.Receipt cancel(Principal principal, @PathVariable UUID id,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @RequestBody Request request) {
        var owner = accounts.requireCustomer(principal.getName());
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_KEY", "Send an Idempotency-Key for this cancellation.");
        }
        if (request.confirm() == null || !request.confirm().isBoolean()) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Supply a boolean confirmation.");
        }
        if (!request.confirm().asBoolean()) {
            throw new ApiFailure(HttpStatus.UNPROCESSABLE_CONTENT, "CONFIRM_REQUIRED",
                    "Confirm the cancellation of all seats in this booking.");
        }
        return cancellations.cancel(owner, id, key);
    }
}
