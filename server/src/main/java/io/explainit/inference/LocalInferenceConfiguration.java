package io.explainit.inference;

public record LocalInferenceConfiguration(String model) {
    public static final String DEFAULT_MODEL = "llama3.1:8b";

    public static LocalInferenceConfiguration fromEnvironment() {
        return fromEnvironment(System.getenv("EXPLAINIT_MODEL"));
    }

    static LocalInferenceConfiguration fromEnvironment(String configured) {
        return new LocalInferenceConfiguration(
            configured == null || configured.isBlank() ? DEFAULT_MODEL : configured);
    }

    public String requireModel() {
        return LocalInference.validateModelName(model);
    }
}
