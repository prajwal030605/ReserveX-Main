package com.reservex.live;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PreDestroy;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
class SeatSocket extends TextWebSocketHandler {
    private static final int MAX_CONNECTIONS = 256;
    private final Map<String, WebSocketSession> sessions = new HashMap<>();
    private final ObjectMapper json;

    // Never wait for a remote client on the committing thread. A full queue can lose a hint.
    // The browser also refreshes on a timer, reconnect and visibility change.
    private final ThreadPoolExecutor delivery = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), Thread.ofPlatform().daemon().name("seat-update-", 0).factory(),
            new ThreadPoolExecutor.DiscardPolicy());

    SeatSocket(ObjectMapper json) {
        this.json = json;
    }

    synchronized boolean full() {
        return sessions.size() >= MAX_CONNECTIONS;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        session.setTextMessageSizeLimit(512);
        session.setBinaryMessageSizeLimit(512);
        synchronized (this) {
            // Two concurrent upgrades can pass the handshake check together.
            if (!full()) {
                sessions.put(session.getId(), new ConcurrentWebSocketSessionDecorator(session, 2000, 8192));
                return;
            }
        }
        session.close(CloseStatus.SERVICE_OVERLOAD);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        session.close(CloseStatus.POLICY_VIOLATION);
    }

    @Override
    public synchronized void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable error) {
        disconnect(session, CloseStatus.SERVER_ERROR);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void committed(SeatChanges.Invalidation change) {
        List<WebSocketSession> targets = subscribers(change.showId());
        if (targets.isEmpty()) return;
        delivery.execute(() -> {
            var message = new TextMessage(json.writeValueAsString(change));
            for (var session : targets) {
                try {
                    if (session.isOpen()) session.sendMessage(message);
                    if (change.type().equals("SHOW_CANCELLED")) disconnect(session, CloseStatus.NORMAL);
                } catch (IOException | RuntimeException failure) {
                    disconnect(session, CloseStatus.SERVER_ERROR);
                }
            }
        });
    }

    private synchronized List<WebSocketSession> subscribers(UUID show) {
        return sessions.values().stream()
                .filter(session -> show.equals(session.getAttributes().get("showId"))).toList();
    }

    private void disconnect(WebSocketSession session, CloseStatus status) {
        afterConnectionClosed(session, status);
        try {
            if (session.isOpen()) session.close(status);
        } catch (IOException | RuntimeException ignored) {
            // Already removed. A broken transport must not interrupt the remaining subscribers.
        }
    }

    @PreDestroy
    void stop() {
        delivery.shutdownNow();
    }
}
