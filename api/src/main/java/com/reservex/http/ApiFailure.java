package com.reservex.http;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;

public class ApiFailure extends RuntimeException {
    final HttpStatus status;
    final String code;
    final List<UUID> conflictingSeatIds;

    public ApiFailure(HttpStatus status, String code, String detail) {
        this(status, code, detail, List.of());
    }

    public ApiFailure(HttpStatus status, String code, String detail, List<UUID> conflictingSeatIds) {
        super(detail);
        this.status = status;
        this.code = code;
        this.conflictingSeatIds = List.copyOf(conflictingSeatIds);
    }
}
