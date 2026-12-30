package com.reservex.payment;

import java.security.Principal;
import java.util.UUID;

import com.reservex.account.Accounts;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class RecoveryController {
    private final Accounts accounts;
    private final AdminCommands commands;
    private final RecoveryQueue jobs;

    RecoveryController(Accounts accounts, AdminCommands commands, RecoveryQueue jobs) {
        this.accounts = accounts;
        this.commands = commands;
        this.jobs = jobs;
    }

    @PostMapping("/api/v1/admin/payments/{id}/reconcile")
    @ResponseStatus(HttpStatus.ACCEPTED)
    AdminCommands.Accepted reconcile(Principal principal, @PathVariable UUID id, @RequestBody AdminCommands.Input input,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        var actor = accounts.requireAdmin(principal.getName());
        return commands.run(actor, "RECONCILE_PAYMENT", id, key, input, () -> jobs.reconcile(id));
    }

    @PostMapping("/api/v1/admin/refunds/{id}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    AdminCommands.Accepted retry(Principal principal, @PathVariable UUID id, @RequestBody AdminCommands.Input input,
            @RequestHeader(value = "Idempotency-Key", required = false) String key) {
        var actor = accounts.requireAdmin(principal.getName());
        return commands.run(actor, "RETRY_REFUND", id, key, input, () -> jobs.retry(id));
    }
}
