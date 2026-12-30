package com.reservex.health;

import java.util.Map;

import com.reservex.http.RequestMetrics;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class HealthController {

    private static final Logger log = LoggerFactory.getLogger(HealthController.class);

    private final JdbcTemplate jdbc;

    HealthController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/v1/health")
    ResponseEntity<?> readiness(HttpServletResponse response) {
        try {
            jdbc.queryForObject("SELECT 1", Integer.class);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(Map.of("status", "UP", "database", "UP"));
        } catch (DataAccessException failure) {
            var requestId = RequestMetrics.requestId(response);
            log.warn("Database readiness failed requestId={} cause={}",
                    requestId, failure.getClass().getSimpleName());

            ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.SERVICE_UNAVAILABLE, "Database unavailable. Try again in a few seconds.");
            problem.setProperty("code", "DATABASE_UNAVAILABLE");
            problem.setProperty("requestId", requestId);

            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .cacheControl(CacheControl.noStore())
                    .header(HttpHeaders.RETRY_AFTER, "5")
                    .body(problem);
        }
    }
}
