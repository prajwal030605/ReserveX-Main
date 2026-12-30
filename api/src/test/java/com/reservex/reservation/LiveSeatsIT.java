package com.reservex.reservation;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.reservex.live.SeatChanges;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@TestPropertySource(properties = "reservex.expiry.enabled=false")
@Timeout(30)
class LiveSeatsIT extends HoldHttpFixture {
    private static final String ORIGIN = "http://127.0.0.1:5173";
    private static final HttpClient CLIENT = HttpClient.newHttpClient();
    @Autowired Reservations reservations;
    @Autowired SeatChanges changes;

    @Test
    void handshakeRequiresAnAllowedOriginAndOnePublicShow() throws Exception {
        String query = "?showId=" + show;
        rejected(query, null, 403);
        rejected(query, ORIGIN + "0", 403);
        rejected("", ORIGIN, 400);
        rejected("?showId=bad", ORIGIN, 400);
        rejected(query + "&showId=" + otherShow, ORIGIN, 400);
        rejected(query + "&token=unused", ORIGIN, 400);
        rejected("?showId=" + UUID.randomUUID(), ORIGIN, 404);
        var socket = connect(query, ORIGIN, new WebSocket.Listener() {});
        socket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(5, TimeUnit.SECONDS);
        db.update("UPDATE shows SET status='DRAFT' WHERE id=?", show);
        rejected(query, ORIGIN, 404);
    }

    @Test
    void aClientCannotChangeTheSubscriptionOrBroadcast() throws Exception {
        var closed = new CompletableFuture<Integer>();
        try (var watcher = new Watcher(show)) {
            var sender = connect("?showId=" + show, ORIGIN, new WebSocket.Listener() {
                @Override
                public CompletionStage<?> onClose(WebSocket socket, int code, String reason) {
                    closed.complete(code);
                    return null;
                }
            });
            sender.sendText("{\"showId\":\"" + otherShow + "\"}", true).get(3, TimeUnit.SECONDS);
            assertEquals(1008, closed.get(3, TimeUnit.SECONDS));
            watcher.silent();
        }
    }

    @Test
    void onlyTheRightNightReceivesCommittedChangesAndReplaysAreSilent() throws Exception {
        var buyer = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        try (var watcher = new Watcher(show); var other = new Watcher(otherShow)) {
            var receipt = hold(buyer, "pair", a5, a6).expect(201);
            var held = watcher.next("SEATS_CHANGED", a5, a6);
            assertEquals(1, live(a5));
            assertEquals(receipt, hold(buyer, "pair", a6, a5).expect(201));
            hold(buyer(), "taken", a6).expect(409);
            watcher.silent();
            var path = "/reservations/" + receipt.get("orderId").asString();
            send(buyer, "DELETE", path, null, null).expect(204);
            assertNotEquals(held, watcher.next("SEATS_CHANGED", a5, a6));
            assertEquals(0, live(a5));
            other.silent();
        }
    }

    @Test
    void theConnectionSeesNothingBeforeCommitOrAfterRollback() throws Exception {
        var a5 = seat("A5");
        var a6 = seat("A6");
        try (var watcher = new Watcher(show)) {
            transaction.executeWithoutResult(tx -> {
                changes.seats(show, List.of(a5));
                watcher.silent();
                tx.setRollbackOnly();
            });
            watcher.silent();
            transaction.executeWithoutResult(tx -> {
                changes.seats(show, List.of(a6));
                watcher.silent();
            });
            watcher.next("SEATS_CHANGED", a6);
        }
    }

    @Test
    void expirySettlementAndCancellationInvalidateOnlyAffectedSeats() throws Exception {
        var owner = buyer();
        var a5 = seat("A5");
        var a6 = seat("A6");
        var expired = timedHold(owner, -1, a5);
        try (var watcher = new Watcher(show)) {
            assertTrue(reservations.expire(expired));
            watcher.next("SEATS_CHANGED", a5);
            var order = timedHold(owner, 120000, a5, a6);
            send(owner, "POST", "/payments", Map.of("orderId", order), "pay").expect(202);
            watcher.next("SEATS_CHANGED", a5, a6);
            assertEquals("CONFIRMED", status(order));
            send(owner, "POST", "/bookings/" + order + "/cancel", Map.of("confirm", true), "cancel").expect(200);
            watcher.next("SEATS_CHANGED", a5, a6);
            assertEquals("CANCELLED", status(order));
            assertEquals(0, live(a6));
        }
    }

    @Test
    void showClosureInvalidatesTheWholeShowAndRejectsResubscription() throws Exception {
        var email = "admin@demo.reservex.test";
        var admin = login(db.queryForObject("SELECT id FROM users WHERE email=?", UUID.class, email), email);
        try (var watcher = new Watcher(show)) {
            send(admin, "POST", "/admin/shows/" + show + "/cancel",
                    Map.of("confirm", true, "reason", "Venue unavailable"), "close-" + show).expect(202);
            watcher.next("SHOW_CANCELLED");
            rejected("?showId=" + show, ORIGIN, 404);
        }
    }

    private final class Watcher implements WebSocket.Listener, AutoCloseable {
        private final LinkedBlockingQueue<String> inbox = new LinkedBlockingQueue<>();
        private final StringBuilder fragments = new StringBuilder();
        private final UUID performance;
        private final WebSocket socket;

        Watcher(UUID performance) throws Exception {
            this.performance = performance;
            this.socket = connect("?showId=" + performance, ORIGIN, this);
        }

        @Override
        public CompletionStage<?> onText(WebSocket socket, CharSequence data, boolean last) {
            fragments.append(data);
            if (last) {
                inbox.add(fragments.toString());
                fragments.setLength(0);
            }
            socket.request(1);
            return null;
        }

        UUID next(String type, UUID... expected) throws InterruptedException {
            var raw = inbox.poll(5, TimeUnit.SECONDS);
            assertNotNull(raw, "Missing public seat invalidation");
            var event = json.readTree(raw);
            assertEquals(4, event.size(), "Only four public fields may be sent");
            assertEquals(performance.toString(), event.get("showId").asString());
            assertEquals(type, event.get("type").asString());
            var seats = event.get("seatIds");
            assertTrue(seats.isArray());
            assertEquals(expected.length, seats.size());
            var ids = new HashSet<UUID>();
            for (var id : seats) ids.add(UUID.fromString(id.asString()));
            assertEquals(Set.of(expected), ids);
            return UUID.fromString(event.get("eventId").asString());
        }

        void silent() {
            try {
                assertTrue(inbox.poll(250, TimeUnit.MILLISECONDS) == null, "Unexpected seat invalidation");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                fail("Interrupted while waiting for a seat update", interrupted);
            }
            assertFalse(socket.isInputClosed(), "Watcher disconnected");
        }

        @Override
        public void close() {
            socket.abort();
        }
    }

    private void rejected(String query, String origin, int status) {
        var error = assertThrows(ExecutionException.class,
                () -> connect(query, origin, new WebSocket.Listener() {}));
        var refusal = assertInstanceOf(WebSocketHandshakeException.class, error.getCause());
        assertEquals(status, refusal.getResponse().statusCode());
    }

    private WebSocket connect(String query, String origin, WebSocket.Listener listener) throws Exception {
        var builder = CLIENT.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(3));
        if (origin != null) builder.header("Origin", origin);
        var uri = URI.create("ws://127.0.0.1:" + port + "/ws/seats" + query);
        return builder.buildAsync(uri, listener).get(5, TimeUnit.SECONDS);
    }
}
