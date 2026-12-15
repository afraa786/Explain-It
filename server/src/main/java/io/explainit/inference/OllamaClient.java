package io.explainit.inference;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class OllamaClient implements LocalInference {
    private static final URI DEFAULT_ENDPOINT = URI.create("http://127.0.0.1:11434");
    private static final int CONTEXT_TOKENS = 4096;
    private static final int RESPONSE_TOKENS = 350;
    private static final int MAX_EXPLAIN_UTF8_BYTES = 10_000;
    private static final String KEEP_ALIVE = "30m";
    private static final ThreadLocal<java.time.Instant> DEADLINE = new ThreadLocal<>();
    private final URI endpoint;
    private final HttpClient client;
    private final Duration statusTimeout;
    private final Duration completionTimeout;
    private final ObjectMapper mapper = new ObjectMapper();

    /** Bounds every completion made by this thread, retries included, until cleared with null. */
    public static void deadline(java.time.Instant deadline) {
        if (deadline == null) DEADLINE.remove();
        else DEADLINE.set(deadline);
    }

    /** Loads the model into memory so the first question does not wait for it. */
    public void warm(String model) throws InferenceException, InterruptedException {
        LocalInference.validateModelName(model);
        String body = mapper.writeValueAsString(Map.of("model", model, "messages", List.of(), "stream", false,
            "keep_alive", KEEP_ALIVE, "options", Map.of("num_ctx", CONTEXT_TOKENS)));
        send(HttpRequest.newBuilder(endpoint.resolve("/api/chat")).timeout(completionTimeout)
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build());
    }

    public OllamaClient() {
        this(DEFAULT_ENDPOINT, Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMinutes(5));
    }

    public OllamaClient(URI endpoint, Duration connectTimeout, Duration requestTimeout) {
        this(endpoint, connectTimeout, requestTimeout, requestTimeout);
    }

    OllamaClient(URI endpoint, Duration connectTimeout, Duration statusTimeout, Duration completionTimeout) {
        if (endpoint == null || !"http".equals(endpoint.getScheme())
            || !"127.0.0.1".equals(endpoint.getHost()) || endpoint.getUserInfo() != null
            || endpoint.getQuery() != null || endpoint.getFragment() != null
            || (endpoint.getPath() != null && !endpoint.getPath().isEmpty() && !endpoint.getPath().equals("/"))
            || endpoint.getPort() < 1 || endpoint.getPort() > 65535) {
            throw new IllegalArgumentException("Ollama must use an HTTP 127.0.0.1 loopback endpoint.");
        }
        this.endpoint = endpoint;
        this.statusTimeout = positive(statusTimeout);
        this.completionTimeout = positive(completionTimeout);
        this.client = HttpClient.newBuilder().connectTimeout(positive(connectTimeout))
            .proxy(ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /**
     * Plain text from the local model, for material larger than the checked answers use. A reply cut
     * off at the response budget is kept up to its last full sentence.
     */
    public String explain(String model, String system, String user)
        throws InferenceException, InterruptedException {
        LocalInference.validateModelName(model);
        if (system.getBytes(StandardCharsets.UTF_8).length + user.getBytes(StandardCharsets.UTF_8).length
            > MAX_EXPLAIN_UTF8_BYTES) {
            throw new InferenceException(InferenceException.Reason.CONTEXT_LIMIT,
                "The code to explain exceeds the local context budget.");
        }
        List<Model> matches = listModels().stream()
            .filter(value -> canonicalName(value.name()).equals(canonicalName(model))).toList();
        if (matches.isEmpty()) {
            throw new InferenceException(InferenceException.Reason.MODEL_NOT_FOUND,
                "The configured model is not downloaded locally.");
        }
        if (matches.stream().anyMatch(value -> !value.local())) {
            throw new InferenceException(InferenceException.Reason.MODEL_NOT_LOCAL,
                "The configured model cannot be verified as a local GGUF model.");
        }
        // The same context size as every other call, so that the model is not reloaded.
        String body = mapper.writeValueAsString(Map.of("model", model, "stream", false, "keep_alive", KEEP_ALIVE,
            "messages", List.of(Map.of("role", "system", "content", system), Map.of("role", "user", "content", user)),
            "options", Map.of("num_ctx", CONTEXT_TOKENS, "num_predict", RESPONSE_TOKENS, "temperature", 0)));
        Duration timeout = completionTimeout;
        if (DEADLINE.get() != null) {
            timeout = Duration.between(java.time.Instant.now(), DEADLINE.get());
            if (timeout.isNegative() || timeout.isZero()) {
                throw new InferenceException(InferenceException.Reason.TIMEOUT, "The model timed out.");
            }
        }
        JsonNode response = parse(send(HttpRequest.newBuilder(endpoint.resolve("/api/chat")).timeout(timeout)
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build()));
        JsonNode content = response.path("message").path("content");
        if (!response.path("model").isString() || !matchesModel(model, response.path("model").stringValue())
            || !content.isString()) throw malformed();
        String text = content.stringValue().strip();
        if ("length".equals(response.path("done_reason").asString(""))) {
            int end = Math.max(text.lastIndexOf(". "), text.lastIndexOf(".\n"));
            if (end > 0) text = text.substring(0, end + 1);
        }
        return text;
    }

    @Override
    public List<Model> listModels() throws InferenceException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve("/api/tags"))
            .timeout(statusTimeout).GET().build();
        JsonNode root = parse(send(request));
        JsonNode models = root.path("models");
        if (!models.isArray()) throw malformed();
        List<Model> result = new ArrayList<>();
        for (JsonNode model : models) {
            JsonNode name = model.path("name");
            if (!name.isString() || name.stringValue().isBlank()) throw malformed();
            JsonNode size = model.path("size");
            JsonNode format = model.path("details").path("format");
            JsonNode digest = model.path("digest");
            String digestValue = digest.isMissingNode() || digest.isNull() ? null
                : digest.isString() ? digest.stringValue() : "";
            boolean local = size.isIntegralNumber() && size.canConvertToLong() && size.longValue() > 0
                && format.isString() && "gguf".equalsIgnoreCase(format.stringValue())
                && emptyRemoteField(model.path("remote_host"))
                && emptyRemoteField(model.path("remote_model"));
            try {
                LocalInference.validateModelName(name.stringValue());
                JsonNode modelName = model.path("model");
                if (!modelName.isMissingNode()) {
                    if (!modelName.isString()) throw new IllegalArgumentException("Invalid model name.");
                    LocalInference.validateModelName(modelName.stringValue());
                }
            } catch (IllegalArgumentException e) {
                local = false;
            }
            result.add(new Model(name.stringValue(), local, digestValue));
        }
        return List.copyOf(result);
    }

    @Override
    public String complete(String model, List<Message> messages) throws InferenceException, InterruptedException {
        return complete(model, messages, false, 0, null);
    }

    @Override
    public String completeJson(String model, List<Message> messages) throws InferenceException, InterruptedException {
        return complete(model, messages, true, 0, null);
    }

    @Override
    public String completeJson(String model, List<Message> messages, double temperature)
        throws InferenceException, InterruptedException {
        return complete(model, messages, true, temperature, null);
    }

    @Override
    public String completeJson(String model, List<Message> messages, Map<String, Object> schema)
        throws InferenceException, InterruptedException {
        return complete(model, messages, true, 0, Objects.requireNonNull(schema));
    }

    @Override
    public String completeJson(String model, List<Message> messages, double temperature, Map<String, Object> schema)
        throws InferenceException, InterruptedException {
        return complete(model, messages, true, temperature, Objects.requireNonNull(schema));
    }

    private String complete(String model, List<Message> messages, boolean json, double temperature,
                            Map<String, Object> schema)
        throws InferenceException, InterruptedException {
        if (!Double.isFinite(temperature) || temperature < 0 || temperature > 1) {
            throw new IllegalArgumentException("Temperature must be between 0 and 1.");
        }
        LocalInference.validateModelName(model);
        Objects.requireNonNull(messages, "messages");
        if (messages.isEmpty() || messages.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("At least one valid message is required.");
        }
        List<Message> requestMessages = List.copyOf(messages);
        long promptBytes = requestMessages.stream()
            .mapToLong(message -> message.content().getBytes(StandardCharsets.UTF_8).length + 128L).sum();
        if (promptBytes > MAX_PROMPT_UTF8_BYTES) {
            throw new InferenceException(InferenceException.Reason.CONTEXT_LIMIT,
                "The local prompt exceeds its context budget. Ask a shorter question or clear conversation history.");
        }
        List<Model> matches = listModels().stream()
            .filter(value -> canonicalName(value.name()).equals(canonicalName(model)))
            .toList();
        if (matches.isEmpty()) {
            throw new InferenceException(InferenceException.Reason.MODEL_NOT_FOUND,
                "The configured model is not downloaded locally.");
        }
        if (matches.stream().anyMatch(value -> !value.local())) {
            throw new InferenceException(InferenceException.Reason.MODEL_NOT_LOCAL,
                "The configured model cannot be verified as a local GGUF model.");
        }
        List<Map<String, String>> payloadMessages = requestMessages.stream()
            .map(message -> Map.of("role", message.role().name().toLowerCase(Locale.ROOT),
                "content", message.content())).toList();
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("model", model);
        payload.put("messages", payloadMessages);
        payload.put("stream", false);
        payload.put("keep_alive", KEEP_ALIVE);
        payload.put("options", json
            ? Map.of("num_ctx", CONTEXT_TOKENS, "num_predict", RESPONSE_TOKENS, "temperature", temperature)
            : Map.of("num_ctx", CONTEXT_TOKENS, "num_predict", RESPONSE_TOKENS));
        if (json) payload.put("format", schema == null ? "json" : schema);
        String body = mapper.writeValueAsString(payload);
        Duration timeout = completionTimeout;
        if (DEADLINE.get() != null) {
            timeout = Duration.between(java.time.Instant.now(), DEADLINE.get());
            if (timeout.isNegative() || timeout.isZero()) {
                throw new InferenceException(InferenceException.Reason.TIMEOUT, "The model timed out.");
            }
        }
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve("/api/chat"))
            .timeout(timeout).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        JsonNode response = parse(send(request));
        if (response.path("done_reason").isString()
            && "length".equals(response.path("done_reason").stringValue())) {
            throw new InferenceException(InferenceException.Reason.CONTEXT_LIMIT,
                "The local model exceeded the response budget. Ask a shorter or more specific question.");
        }
        JsonNode message = response.path("message");
        JsonNode content = message.path("content");
        if (!response.path("done").isBoolean() || !response.path("done").booleanValue()
            || !response.path("model").isString()
            || !matchesModel(model, response.path("model").stringValue())
            || !message.path("role").isString() || !"assistant".equals(message.path("role").stringValue())
            || !content.isString()) throw malformed();
        return content.stringValue();
    }

    public static boolean matchesModel(String configured, String discovered) {
        return canonicalName(configured).equals(canonicalName(discovered));
    }

    private static String canonicalName(String name) {
        String normalized = name.toLowerCase(Locale.ROOT);
        return normalized.contains(":") ? normalized : normalized + ":latest";
    }

    String send(HttpRequest request) throws InferenceException, InterruptedException {
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                String error = response.body().toLowerCase(Locale.ROOT);
                if (response.statusCode() == 413 || ((response.statusCode() == 400
                    || response.statusCode() == 422) && (error.contains("context length")
                    || error.contains("context window") || error.contains("too many tokens")
                    || error.contains("prompt too long") || error.contains("maximum context")))) {
                    throw new InferenceException(InferenceException.Reason.CONTEXT_LIMIT,
                        "The local model context limit was exceeded. Ask a shorter question or clear history.");
                }
                throw new InferenceException(InferenceException.Reason.HTTP_ERROR,
                    "Ollama returned HTTP " + response.statusCode() + ".");
            }
            return response.body();
        } catch (HttpTimeoutException e) {
            throw new InferenceException(InferenceException.Reason.TIMEOUT,
                "The model timed out: Ollama request exceeded its time limit. Retry, raise EXPLAINIT_CHAT_TIMEOUT, "
                    + "or select a smaller local model.", e);
        } catch (IOException e) {
            throw new InferenceException(InferenceException.Reason.UNAVAILABLE,
                "Cannot connect to the local Ollama runtime.", e);
        }
    }

    JsonNode parse(String body) throws InferenceException {
        try {
            JsonNode result = mapper.readTree(body);
            if (result == null || !result.isObject()) throw malformed();
            return result;
        } catch (tools.jackson.core.JacksonException e) {
            throw new InferenceException(InferenceException.Reason.MALFORMED_RESPONSE,
                "Ollama returned a malformed response. Check the local runtime and retry.", e);
        }
    }

    private static boolean emptyRemoteField(JsonNode value) {
        return value.isMissingNode() || value.isNull() || (value.isString() && value.stringValue().isBlank());
    }

    private static InferenceException malformed() {
        return new InferenceException(InferenceException.Reason.MALFORMED_RESPONSE,
            "Ollama returned a malformed response or a different model. Check the local runtime and retry.");
    }

    private static Duration positive(Duration duration) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException("Timeouts must be positive.");
        }
        return duration;
    }
}
