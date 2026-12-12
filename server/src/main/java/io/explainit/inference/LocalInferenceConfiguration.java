package io.explainit.inference;

public record LocalInferenceConfiguration(String model) {
    public static final String DEFAULT_MODEL = "llama3.1:8b";

    /** Tried in this order when the default model is not installed. */
    private static final java.util.List<String> FALLBACKS =
        java.util.List.of("llama3.1:8b", "gemma:7b", "gemma:2b");
    private static volatile String fallbackInUse;

    public static LocalInferenceConfiguration fromEnvironment() {
        String configured = System.getenv("EXPLAINIT_MODEL");
        String fallback = fallbackInUse;
        return fromEnvironment((configured == null || configured.isBlank()) && fallback != null
            ? fallback : configured);
    }

    /** The best installed model to use instead of a missing default, if there is one. */
    public static java.util.Optional<String> fallback(java.util.List<LocalInference.Model> installed) {
        java.util.function.Predicate<String> present = name -> installed.stream()
            .anyMatch(model -> model.local() && OllamaClient.matchesModel(name, model.name()));
        if (present.test(DEFAULT_MODEL)) return java.util.Optional.empty();
        return FALLBACKS.stream().filter(present).findFirst();
    }

    /** Used by this process while EXPLAINIT_MODEL is unset. Null restores the default. */
    public static void useFallback(String model) {
        fallbackInUse = model;
    }

    static LocalInferenceConfiguration fromEnvironment(String configured) {
        return new LocalInferenceConfiguration(
            configured == null || configured.isBlank() ? DEFAULT_MODEL : configured);
    }

    public String requireModel() {
        return LocalInference.validateModelName(model);
    }
}
