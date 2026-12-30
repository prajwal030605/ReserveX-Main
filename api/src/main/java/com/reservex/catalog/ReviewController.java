package com.reservex.catalog;

import java.security.Principal;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.Page;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/events")
class ReviewController {
    private final Accounts accounts;
    private final Moderation moderation;

    ReviewController(Accounts accounts, Moderation moderation) {
        this.accounts = accounts;
        this.moderation = moderation;
    }

    @ModelAttribute(name = "reviewer", binding = false)
    UUID reviewer(Principal principal) {
        return accounts.requireAdmin(principal.getName());
    }

    @GetMapping
    Page<Moderation.Pending> pending(@RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return moderation.pending(cursor, limit);
    }

    @GetMapping("/{id}")
    Moderation.Preview preview(@ModelAttribute("reviewer") UUID reviewer, @PathVariable UUID id) {
        return moderation.preview(reviewer, id);
    }

    @PostMapping("/{id}/review")
    Moderation.Preview review(@ModelAttribute("reviewer") UUID reviewer, @PathVariable UUID id,
            @Valid @RequestBody Moderation.Review input) {
        return moderation.decide(reviewer, id, input);
    }
}
