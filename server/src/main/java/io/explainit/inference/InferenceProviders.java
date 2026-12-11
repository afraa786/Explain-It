package io.explainit.inference;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

public final class InferenceProviders {
    private InferenceProviders() { }

    public static ChatInference chat() {
        return chat(System.getenv(), OllamaClient::new, CloudConsent.terminal());
    }

    public static EmbeddingInference cloudEmbeddings() {
        return new CloudEmbeddingInference(CloudConfiguration.from(System.getenv()), CloudConsent.terminal(),
            Duration.ofSeconds(2), Duration.ofSeconds(60));
    }

    static ChatInference chat(Map<String, String> env, Supplier<LocalInference> local, CloudConsent consent) {
        return chat(env, local, consent, Duration.ofSeconds(60));
    }

    static ChatInference chat(Map<String, String> env, Supplier<LocalInference> local, CloudConsent consent,
                              Duration timeout) {
        String selection = env.getOrDefault("EXPLAINIT_AI_PROVIDER", "local").toLowerCase(Locale.ROOT);
        if ("local".equals(selection)) return localProvider(local, "local");
        if (!"cloud".equals(selection) && !"auto".equals(selection)) {
            throw new IllegalArgumentException("EXPLAINIT_AI_PROVIDER must be local, cloud, or auto.");
        }
        String base = env.get("EXPLAINIT_CLOUD_BASE_URL");
        String model = env.get("EXPLAINIT_CLOUD_MODEL");
        if ("auto".equals(selection) && (base == null || base.isBlank() || model == null || model.isBlank())) {
            return localProvider(local, "local (cloud not configured)");
        }
        CloudConfiguration config = CloudConfiguration.from(env);
        ChatInference cloud = new CloudChatInference(config, consent, Duration.ofSeconds(2), timeout);
        if ("cloud".equals(selection)) return cloud;
        return (localModel, messages) -> {
            try {
                return cloud.inferJson(localModel, messages);
            } catch (InferenceException e) {
                if (e.reason() != InferenceException.Reason.UNAVAILABLE
                    && e.reason() != InferenceException.Reason.TIMEOUT
                    && e.reason() != InferenceException.Reason.RATE_LIMIT
                    && e.reason() != InferenceException.Reason.SERVER_ERROR
                    && e.reason() != InferenceException.Reason.CONSENT_REQUIRED) throw e;
                return localProvider(local, "local (cloud fallback: " + e.reason().name().toLowerCase(Locale.ROOT) + ")")
                    .inferJson(localModel, messages);
            }
        };
    }

    private static ChatInference localProvider(Supplier<LocalInference> local, String label) {
        return (model, messages) -> {
            LocalInference.validateModelName(model);
            return new ChatInference.Reply(local.get().completeJson(model, messages), label);
        };
    }
}
