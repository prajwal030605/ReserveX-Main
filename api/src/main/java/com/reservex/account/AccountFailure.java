package com.reservex.account;

import org.springframework.http.HttpStatus;

class AccountFailure extends RuntimeException {
    final HttpStatus status;
    final String code;

    AccountFailure(HttpStatus status, String code, String detail) {
        super(detail);
        this.status = status;
        this.code = code;
    }
}
