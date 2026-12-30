package com.reservex.reservation;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.reservex.http.ApiFailure;
import com.reservex.http.Page;
import org.springframework.http.HttpStatus;

record Hold(UUID orderId, UUID showId, String status, List<UUID> showSeatIds, List<String> seatLabels,
            long totalPaise, String currency, Instant serverNow, Instant expiresAt,
            @JsonInclude(JsonInclude.Include.NON_DEFAULT) Boolean paymentPending) implements Page.Item {
    @Override
    public UUID id() {
        return orderId;
    }

    static ApiFailure missing() {
        return new ApiFailure(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "Choose a reservation from your account.");
    }

    static ApiFailure expired() {
        return new ApiFailure(HttpStatus.GONE, "HOLD_EXPIRED", "This hold has expired. Choose seats again.");
    }
}
