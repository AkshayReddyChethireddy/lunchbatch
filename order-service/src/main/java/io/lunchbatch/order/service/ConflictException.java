package io.lunchbatch.order.service;

/** The request is valid but conflicts with current state (cutoff passed, sold out, in-flight retry). */
public class ConflictException extends RuntimeException {
    private final String code;

    public ConflictException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
