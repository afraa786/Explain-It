package io.explainit.analyzer;

import java.util.Objects;

public final class ProjectAnalysisFailure {

    private final String analyzerName;
    private final String message;

    public ProjectAnalysisFailure(String analyzerName, String message) {
        this.analyzerName = Objects.requireNonNull(analyzerName, "analyzerName");
        this.message = Objects.requireNonNull(message, "message");
    }

    public String getAnalyzerName() {
        return analyzerName;
    }

    public String getMessage() {
        return message;
    }
}
