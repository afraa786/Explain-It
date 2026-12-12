package io.explainit.cli;

import io.explainit.inference.EmbeddingConfiguration;
import io.explainit.inference.InferenceException;
import io.explainit.inference.LocalInferenceConfiguration;

/** One short, actionable line for a missing local prerequisite. */
final class SetupHint {
    private SetupHint() { }

    static String chat(InferenceException error) {
        return of(error, LocalInferenceConfiguration.fromEnvironment().model());
    }

    static String embedding(InferenceException error) {
        return of(error, EmbeddingConfiguration.fromEnvironment().model());
    }

    static String of(InferenceException error, String model) {
        String fix = switch (error.reason()) {
            case UNAVAILABLE -> "install Ollama from https://ollama.com/download, then run: ollama serve";
            case MODEL_NOT_FOUND -> "ollama pull " + model;
            default -> null;
        };
        return fix == null ? "Run 'explainit doctor' to check your setup."
            : "Fix: " + fix + " (check with: explainit doctor)";
    }
}
