package io.explainit.inference;

public record LocalInferenceConfiguration(String model) {
    public static LocalInferenceConfiguration fromEnvironment() {
        return new LocalInferenceConfiguration(System.getenv("EXPLAINIT_MODEL"));
    }

    public String requireModel() {
        return LocalInference.validateModelName(model);
    }
}
