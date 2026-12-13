package com.hebao.recognition;

public class RecognitionException extends RuntimeException {

    private final boolean transientFailure;

    public RecognitionException(String message, boolean transientFailure, Throwable cause) {
        super(message, cause);
        this.transientFailure = transientFailure;
    }

    public boolean isTransientFailure() {
        return transientFailure;
    }
}
