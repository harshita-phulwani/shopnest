package com.shopnest.web;

/** A refusal with a stable code. Codes are safe to show and never carry internal detail. */
public class ApiException extends RuntimeException {
    final int status;

    public ApiException(int status, String code) {
        super(code);
        this.status = status;
    }
}
