package com.reservex.http;

import org.springframework.http.HttpStatus;

public class ApiFailure extends RuntimeException {
    final HttpStatus status;
    final String code;

    public ApiFailure(HttpStatus status, String code, String detail) {
        super(detail);
        this.status = status;
        this.code = code;
    }
}
