package com.reservex.live;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.server.HandshakeInterceptor;

@Configuration(proxyBeanMethods = false)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableWebSocket
class SeatSocketConfig implements WebSocketConfigurer, HandshakeInterceptor {
    private final SeatSocket socket;
    private final JdbcTemplate db;
    private final List<String> origins;

    SeatSocketConfig(SeatSocket socket, JdbcTemplate db, @Value("${reservex.allowed-origins}") List<String> origins) {
        this.socket = socket;
        this.db = db;
        this.origins = origins;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(socket, "/ws/seats").addInterceptors(this).setAllowedOrigins(origins.toArray(String[]::new));
    }

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
            WebSocketHandler handler, Map<String, Object> attributes) {
        var origin = request.getHeaders().get(HttpHeaders.ORIGIN);
        if (origin == null || origin.size() != 1 || !origins.contains(origin.getFirst())) {
            return reject(response, HttpStatus.FORBIDDEN);
        }

        // The complete query identifies one immutable subscription. No tokens or extra parameters.
        String query = request.getURI().getRawQuery();
        if (query == null || !query.matches("showId=[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            return reject(response, HttpStatus.BAD_REQUEST);
        }
        if (socket.full()) return reject(response, HttpStatus.TOO_MANY_REQUESTS);
        UUID show = UUID.fromString(query.substring("showId=".length()));
        boolean visible = db.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM shows h JOIN events e ON e.id = h.event_id JOIN venues v ON v.id = h.venue_id
                    WHERE h.id = ? AND h.status = 'PUBLISHED' AND e.status = 'APPROVED'
                      AND h.starts_at > statement_timestamp() AND v.archived_at IS NULL
                )
                """, Boolean.class, show);
        if (!visible) return reject(response, HttpStatus.NOT_FOUND);
        attributes.put("showId", show);
        return true;
    }

    private boolean reject(ServerHttpResponse response, HttpStatus status) {
        response.setStatusCode(status);
        return false;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
            WebSocketHandler handler, Exception failure) {}
}
