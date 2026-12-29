package com.reservex.account;

import java.io.IOException;
import java.util.UUID;

import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.databind.ObjectMapper;

@RestControllerAdvice(assignableTypes = AccountController.class)
class AccountErrors {
    private static final Logger log = LoggerFactory.getLogger(AccountErrors.class);
    private final ObjectMapper json;

    private record Problem(int status, String title, String code, String detail, UUID requestId) {}

    AccountErrors(ObjectMapper json) {
        this.json = json;
    }

    @ExceptionHandler(AccountFailure.class)
    void failed(AccountFailure failure, HttpServletResponse response) throws IOException {
        send(response, failure.status, failure.code, failure.getMessage());
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HttpMessageNotReadableException.class})
    void invalid(HttpServletResponse response) throws IOException {
        send(response, HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Check the supplied account details.");
    }

    @ExceptionHandler({DataAccessException.class, InternalAuthenticationServiceException.class})
    void unavailable(HttpServletResponse response) throws IOException {
        send(response, HttpStatus.SERVICE_UNAVAILABLE, "ACCOUNT_SERVICE_UNAVAILABLE",
                "Account services are temporarily unavailable. Try again soon.");
    }

    void send(HttpServletResponse response, HttpStatus status, String code, String detail) throws IOException {
        var problem = new Problem(status.value(), status.getReasonPhrase(), code, detail, UUID.randomUUID());
        log.info("account requestId={} status={} code={}", problem.requestId(), status.value(), code);
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setHeader("Cache-Control", "no-store");
        if (status == HttpStatus.TOO_MANY_REQUESTS) response.setHeader("Retry-After", "60");
        if (status == HttpStatus.SERVICE_UNAVAILABLE) response.setHeader("Retry-After", "5");
        json.writeValue(response.getOutputStream(), problem);
    }
}
