package io.explainit.qa;

import java.io.IOException;

public final class IndexUnavailableException extends IOException {
    public IndexUnavailableException(String message) {
        super(message);
    }

    public IndexUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
