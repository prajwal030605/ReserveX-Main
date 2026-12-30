package com.reservex.http;

import java.io.IOException;
import java.util.UUID;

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

@RestControllerAdvice(basePackages = {"com.reservex.account", "com.reservex.catalog"})
public class ApiErrors {
    private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);
    private final ObjectMapper json;

    private record Problem(int status, String title, String code, String detail, UUID requestId) {}

    ApiErrors(ObjectMapper json) {
        this.json = json;
    }

    @ExceptionHandler(ApiFailure.class)
    void failed(ApiFailure failure, HttpServletResponse response) throws IOException {
        send(response, failure.status, failure.code, failure.getMessage());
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
        send(response, HttpStatus.SERVICE_UNAVAILABLE,
                catalog ? "CATALOG_UNAVAILABLE" : "ACCOUNT_SERVICE_UNAVAILABLE",
                "Service temporarily unavailable. Try again soon.");
    }

    public void send(HttpServletResponse response, HttpStatus status, String code, String detail) throws IOException {
        var problem = new Problem(status.value(), status.getReasonPhrase(), code, detail, UUID.randomUUID());
        log.info("api requestId={} status={} code={}", problem.requestId(), status.value(), code);
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        if (status == HttpStatus.TOO_MANY_REQUESTS) response.setHeader("Retry-After", "60");
        if (status == HttpStatus.SERVICE_UNAVAILABLE) response.setHeader("Retry-After", "5");
        json.writeValue(response.getOutputStream(), problem);
    }
}
