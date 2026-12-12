package io.explainit.inference;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

public final class CloudChatInference implements ChatInference {
    private final CloudConfiguration config;
    private final CloudTransport transport;

    public CloudChatInference(CloudConfiguration config, CloudConsent consent, Duration connect, Duration timeout) {
        this.config = Objects.requireNonNull(config);
        CloudConfiguration.validModel(config.chatModel(), "chat");
        transport = new CloudTransport(config, consent, connect, timeout);
    }

    @Override
    public Reply inferJson(String ignored, List<LocalInference.Message> messages)
        throws InferenceException, InterruptedException {
        return complete(messages, 0);
    }

    @Override
    public Reply retryJson(String ignored, List<LocalInference.Message> messages, double temperature)
        throws InferenceException, InterruptedException {
        return complete(messages, temperature);
    }

    private Reply complete(List<LocalInference.Message> messages, double temperature)
        throws InferenceException, InterruptedException {
        if (!Double.isFinite(temperature) || temperature < 0 || temperature > 1) {
            throw new IllegalArgumentException("Temperature must be between 0 and 1.");
        }
        if (messages == null || messages.isEmpty() || messages.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("At least one valid message is required.");
        }
        long bytes = messages.stream().mapToLong(message ->
            message.content().getBytes(StandardCharsets.UTF_8).length + 128L).sum();
        if (bytes > LocalInference.MAX_PROMPT_UTF8_BYTES) {
            throw new InferenceException(InferenceException.Reason.CONTEXT_LIMIT, "Cloud prompt exceeds its size limit.");
        }
        var requestMessages = messages.stream().map(message -> Map.of(
            "role", message.role().name().toLowerCase(Locale.ROOT), "content", message.content())).toList();
        String reviewText = messages.stream().map(LocalInference.Message::content)
            .collect(java.util.stream.Collectors.joining("\n"));
        JsonNode response = transport.post("chat/completions",
            Map.of("model", config.chatModel(), "messages", requestMessages, "stream", false,
                "temperature", temperature, "max_tokens", 768, "response_format", Map.of("type", "json_object")), reviewText);
        JsonNode choices = response.path("choices");
        if (!response.path("model").isString() || !config.chatModel().equals(response.path("model").stringValue())
            || !choices.isArray() || choices.size() != 1) throw CloudTransport.malformed();
        JsonNode choice = choices.get(0);
        if (!choice.path("index").isIntegralNumber() || choice.path("index").intValue() != 0
            || !choice.path("finish_reason").isString()) throw CloudTransport.malformed();
        if ("length".equals(choice.path("finish_reason").stringValue())) {
            throw new InferenceException(InferenceException.Reason.CONTEXT_LIMIT,
                "Cloud response exceeded its limit. Ask a shorter question.");
        }
        JsonNode message = choice.path("message");
        JsonNode content = message.path("content");
        if (!"stop".equals(choice.path("finish_reason").stringValue())
            || !message.path("role").isString() || !"assistant".equals(message.path("role").stringValue())
            || (!message.path("refusal").isMissingNode() && !message.path("refusal").isNull())
            || !content.isString() || content.stringValue().isBlank() || content.stringValue().length() > 12000
            || (config.key() != null && content.stringValue().contains(config.key()))) {
            throw CloudTransport.malformed();
        }
        return new Reply(content.stringValue(), "cloud");
    }
}
