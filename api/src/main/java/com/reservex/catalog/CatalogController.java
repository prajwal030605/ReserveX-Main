package com.reservex.catalog;

import java.security.Principal;
import java.util.UUID;

import com.reservex.account.Accounts;
import com.reservex.http.Page;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/organizer")
class CatalogController {
    private final Accounts accounts;
    private final Venues venues;
    private final Events events;
    private final Moderation moderation;

    CatalogController(Accounts accounts, Venues venues, Events events, Moderation moderation) {
        this.accounts = accounts;
        this.venues = venues;
        this.events = events;
        this.moderation = moderation;
    }

    // Resolved before request binding. A URL parameter or JSON field cannot supply the owner.
    @ModelAttribute(name = "organizer", binding = false)
    UUID organizer(Principal principal) {
        return accounts.requireOrganizer(principal.getName());
    }

    @GetMapping("/venues")
    Page<Venues.Summary> venues(@ModelAttribute("organizer") UUID owner, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return venues.list(owner, cursor, limit);
    }

    @GetMapping("/venues/{id}")
    Venues.Detail venue(@ModelAttribute("organizer") UUID owner, @PathVariable UUID id) {
        return venues.get(owner, id);
    }

    @PostMapping("/venues")
    @ResponseStatus(HttpStatus.CREATED)
    Venues.Detail createVenue(@ModelAttribute("organizer") UUID owner, @Valid @RequestBody Venues.Input input) {
        return venues.create(owner, input);
    }

    @PatchMapping("/venues/{id}")
    Venues.Detail editVenue(@ModelAttribute("organizer") UUID owner, @PathVariable UUID id,
            @Valid @RequestBody Venues.Input input) {
        return venues.edit(owner, id, input);
    }

    @GetMapping("/events")
    Page<Events.Summary> events(@ModelAttribute("organizer") UUID owner, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return events.list(owner, cursor, limit);
    }

    @GetMapping("/events/{id}")
    Events.Detail event(@ModelAttribute("organizer") UUID owner, @PathVariable UUID id) {
        return events.get(owner, id);
    }

    @PostMapping("/events")
    @ResponseStatus(HttpStatus.CREATED)
    Events.Detail createEvent(@ModelAttribute("organizer") UUID owner, @Valid @RequestBody Events.Input input) {
        return events.create(owner, input);
    }

    @PatchMapping("/events/{id}")
    Events.Detail editEvent(@ModelAttribute("organizer") UUID owner, @PathVariable UUID id,
            @Valid @RequestBody Events.Input input) {
        return events.edit(owner, id, input);
    }

    @PostMapping("/events/{id}/shows")
    @ResponseStatus(HttpStatus.CREATED)
    Events.Configured createShow(@ModelAttribute("organizer") UUID owner, @PathVariable UUID id,
            @Valid @RequestBody Shows.Input input) {
        return events.addShow(owner, id, input);
    }

    @PostMapping("/events/{id}/submit")
    Events.Detail submit(@ModelAttribute("organizer") UUID owner, @PathVariable UUID id,
            @Valid @RequestBody Moderation.Submission input) {
        return moderation.submit(owner, id, input.version());
    }

    @PatchMapping("/shows/{id}")
    Events.Configured editShow(@ModelAttribute("organizer") UUID owner, @PathVariable UUID id,
            @Valid @RequestBody Shows.Input input) {
        return events.editShow(owner, id, input);
    }
}
