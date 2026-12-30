package com.reservex.http;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.transaction.TransactionException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.databind.ObjectMapper;

@RestControllerAdvice(basePackages = {"com.reservex.account", "com.reservex.catalog",
        "com.reservex.reservation", "com.reservex.payment", "com.reservex.ticket",
        "com.reservex.reporting", "com.reservex.operations"})
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);
    private final ObjectMapper json;

    private record Problem(int status, String title, String code, String detail, UUID requestId,
                           @JsonInclude(JsonInclude.Include.NON_EMPTY) List<UUID> conflictingSeatIds) {}

    ApiErrors(ObjectMapper json) {
        this.json = json;
    }

    @ExceptionHandler(ApiFailure.class)
    void failed(ApiFailure failure, HttpServletResponse response) throws IOException {
        send(response, failure.status, failure.code, failure.getMessage(), failure.conflictingSeatIds);
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class})
    void invalid(HttpServletResponse response) throws IOException {
        send(response, HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Check the supplied fields and try again.");
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, InternalAuthenticationServiceException.class})
    void unavailable(HttpServletRequest request, HttpServletResponse response) throws IOException {
        boolean catalog = request.getRequestURI().startsWith("/api/v1/organizer/")
                || request.getRequestURI().startsWith("/api/v1/events")
                || request.getRequestURI().startsWith("/api/v1/admin/events");
        boolean reservations = request.getRequestURI().startsWith("/api/v1/reservations")
                || request.getRequestURI().startsWith("/api/v1/shows/")
                || request.getRequestURI().equals("/api/v1/me/holds");
        String code = catalog ? "CATALOG_UNAVAILABLE" : "ACCOUNT_SERVICE_UNAVAILABLE";
        if (request.getRequestURI().startsWith("/api/v1/payments")) code = "PAYMENTS_UNAVAILABLE";
        if (request.getRequestURI().startsWith("/api/v1/bookings")
                || request.getRequestURI().startsWith("/api/v1/tickets")
                || request.getRequestURI().endsWith("/entry")
                || request.getRequestURI().endsWith("/check-ins")) code = "TICKETS_UNAVAILABLE";
        send(response, HttpStatus.SERVICE_UNAVAILABLE, reservations ? "RESERVATIONS_UNAVAILABLE" : code,
                "Service temporarily unavailable. Try again soon.");
    }

    public void send(HttpServletResponse response, HttpStatus status, String code, String detail) throws IOException {
        send(response, status, code, detail, List.of());
    }

    private void send(HttpServletResponse response, HttpStatus status, String code, String detail,
            List<UUID> conflicts) throws IOException {
        var problem = new Problem(status.value(), status.getReasonPhrase(), code, detail, RequestMetrics.requestId(response), conflicts);
        log.info("api requestId={} status={} code={}", problem.requestId(), status.value(), code);
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        if (status == HttpStatus.TOO_MANY_REQUESTS) response.setHeader("Retry-After", "60");
        if (status == HttpStatus.SERVICE_UNAVAILABLE) response.setHeader("Retry-After", "5");
        json.writeValue(response.getOutputStream(), problem);
    }
}
