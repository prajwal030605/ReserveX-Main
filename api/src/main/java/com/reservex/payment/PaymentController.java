package com.reservex.payment;

import java.net.URI;
import java.security.Principal;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.ApiFailure;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/payments")
class PaymentController {
    record Request(@NotNull UUID orderId) {}

    private final Accounts accounts;
    private final PaymentAttempts attempts;
    private final PaymentDispatch dispatch;

    PaymentController(Accounts accounts, PaymentAttempts attempts, PaymentDispatch dispatch) {
        this.accounts = accounts;
        this.attempts = attempts;
        this.dispatch = dispatch;
    }

    @PostMapping
    ResponseEntity<PaymentAttempts.Receipt> start(Principal principal,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            @Valid @RequestBody Request request) {
        var customer = accounts.requireCustomer(principal.getName());
        if (key == null || !key.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "INVALID_KEY", "Send one Idempotency-Key for this request.");
        }

        // The transaction has returned its connection before contacting the simulated provider.
        var accepted = attempts.start(customer, request.orderId(), key);
        var receipt = accepted.receipt();
        if (accepted.fresh()) dispatch.send(receipt.paymentId());
        return ResponseEntity.accepted().location(URI.create("/api/v1/payments/" + receipt.paymentId()))
                .body(receipt);
    }

    @GetMapping("/{id}")
    PaymentAttempts.Receipt read(Principal principal, @PathVariable UUID id) {
        return attempts.read(accounts.requireCustomer(principal.getName()), id);
    }
}
