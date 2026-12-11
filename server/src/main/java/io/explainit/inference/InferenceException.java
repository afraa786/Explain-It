package io.explainit.inference;

public final class InferenceException extends Exception {
    public enum Reason {
        UNAVAILABLE, TIMEOUT, HTTP_ERROR, MALFORMED_RESPONSE, MODEL_NOT_FOUND, MODEL_NOT_LOCAL, CONTEXT_LIMIT,
        RATE_LIMIT, SERVER_ERROR, CONSENT_REQUIRED, CONFIGURATION
    }

    private final Reason reason;

    public InferenceException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public InferenceException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
