package com.reservex.live;

import java.util.List;
import java.util.UUID;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

// Construct the public message at the write site. No private order state crosses this boundary.
@Component
public class SeatChanges {
    record Invalidation(UUID showId, String type, UUID eventId, List<UUID> seatIds) {}

    private final ApplicationEventPublisher events;

    SeatChanges(ApplicationEventPublisher events) {
        this.events = events;
    }

    public void seats(UUID show, List<UUID> seats) {
        events.publishEvent(new Invalidation(show, "SEATS_CHANGED", UUID.randomUUID(), List.copyOf(seats)));
    }

    public void cancelled(UUID show) {
        events.publishEvent(new Invalidation(show, "SHOW_CANCELLED", UUID.randomUUID(), List.of()));
    }
}
