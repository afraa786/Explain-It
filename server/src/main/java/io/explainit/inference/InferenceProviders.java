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
        return new ChatInference() {
            @Override
            public Reply inferJson(String model, java.util.List<LocalInference.Message> messages)
                throws InferenceException, InterruptedException {
                return call(model, messages, false, 0, null);
            }

            @Override
            public Reply inferJson(String model, java.util.List<LocalInference.Message> messages, Map<String, Object> schema)
                throws InferenceException, InterruptedException {
                return call(model, messages, false, 0, schema);
            }

            @Override
            public Reply retryJson(String model, java.util.List<LocalInference.Message> messages, double temperature)
                throws InferenceException, InterruptedException {
                return call(model, messages, true, temperature, null);
            }

            @Override
            public Reply retryJson(String model, java.util.List<LocalInference.Message> messages, double temperature,
                                   Map<String, Object> schema) throws InferenceException, InterruptedException {
                return call(model, messages, true, temperature, schema);
            }

            private Reply call(String model, java.util.List<LocalInference.Message> messages,
                               boolean retry, double temperature, Map<String, Object> schema)
                throws InferenceException, InterruptedException {
                try {
                    return retry ? cloud.retryJson(model, messages, temperature, schema)
                        : cloud.inferJson(model, messages, schema);
                } catch (InferenceException e) {
                    if (e.reason() != InferenceException.Reason.UNAVAILABLE
                        && e.reason() != InferenceException.Reason.TIMEOUT
                        && e.reason() != InferenceException.Reason.RATE_LIMIT
                        && e.reason() != InferenceException.Reason.SERVER_ERROR
                        && e.reason() != InferenceException.Reason.CONSENT_REQUIRED) throw e;
                    ChatInference fallback = localProvider(local,
                        "local (cloud fallback: " + e.reason().name().toLowerCase(Locale.ROOT) + ")");
                    return retry ? fallback.retryJson(model, messages, temperature, schema)
                        : fallback.inferJson(model, messages, schema);
                }
            }
        };
    }

    private static ChatInference localProvider(Supplier<LocalInference> local, String label) {
        return new ChatInference() {
            @Override
            public Reply inferJson(String model, java.util.List<LocalInference.Message> messages)
                throws InferenceException, InterruptedException {
                LocalInference.validateModelName(model);
                return new Reply(local.get().completeJson(model, messages), label);
            }

            @Override
            public Reply inferJson(String model, java.util.List<LocalInference.Message> messages, Map<String, Object> schema)
                throws InferenceException, InterruptedException {
                LocalInference.validateModelName(model);
                LocalInference client = local.get();
                return new Reply(schema == null ? client.completeJson(model, messages)
                    : client.completeJson(model, messages, schema), label);
            }

            @Override
            public Reply retryJson(String model, java.util.List<LocalInference.Message> messages, double temperature)
                throws InferenceException, InterruptedException {
                LocalInference.validateModelName(model);
                return new Reply(local.get().completeJson(model, messages, temperature), label);
            }

            @Override
            public Reply retryJson(String model, java.util.List<LocalInference.Message> messages, double temperature,
                                   Map<String, Object> schema) throws InferenceException, InterruptedException {
                LocalInference.validateModelName(model);
                LocalInference client = local.get();
                return new Reply(schema == null ? client.completeJson(model, messages, temperature)
                    : client.completeJson(model, messages, temperature, schema), label);
            }
        };
    }
}
