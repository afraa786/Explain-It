package io.explainit.inference;

import java.util.Map;

public record EmbeddingConfiguration(String model, int dimensions) {
    public static final String DEFAULT_MODEL = "nomic-embed-text";
    public static final int DEFAULT_DIMENSIONS = 768;

    public EmbeddingConfiguration {
        LocalInference.validateModelName(model);
        if (dimensions < 1 || dimensions > 8192) {
            throw new IllegalArgumentException("Embedding dimensions must be between 1 and 8192.");
        }
    }

    public static EmbeddingConfiguration fromEnvironment() {
        return fromEnvironment(System.getenv());
    }

    static EmbeddingConfiguration fromEnvironment(Map<String, String> environment) {
        String configured = environment.get("EXPLAINIT_EMBEDDING_MODEL");
        return new EmbeddingConfiguration(
            configured == null || configured.isBlank() ? DEFAULT_MODEL : configured, DEFAULT_DIMENSIONS);
    }
}
