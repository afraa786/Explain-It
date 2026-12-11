package io.explainit.inference;

import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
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
    private final URI endpoint;
    private final HttpClient client;
    private final Duration statusTimeout;
    private final Duration completionTimeout;
    private final ObjectMapper mapper = new ObjectMapper();

    public OllamaClient() {
        this(DEFAULT_ENDPOINT, Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMinutes(5));
    }

    public OllamaClient(URI endpoint, Duration connectTimeout, Duration requestTimeout) {
        this(endpoint, connectTimeout, requestTimeout, requestTimeout);
    }

    private OllamaClient(URI endpoint, Duration connectTimeout, Duration statusTimeout, Duration completionTimeout) {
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
            result.add(new Model(name.stringValue(), local));
        }
        return List.copyOf(result);
    }

    @Override
    public String complete(String model, List<Message> messages) throws InferenceException, InterruptedException {
        LocalInference.validateModelName(model);
        Objects.requireNonNull(messages, "messages");
        if (messages.isEmpty() || messages.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("At least one valid message is required.");
        }
        List<Message> requestMessages = List.copyOf(messages);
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
        String body = mapper.writeValueAsString(Map.of("model", model, "messages", payloadMessages, "stream", false));
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve("/api/chat"))
            .timeout(completionTimeout).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        JsonNode response = parse(send(request));
        JsonNode message = response.path("message");
        JsonNode content = message.path("content");
        if (!response.path("done").isBoolean() || !response.path("done").booleanValue()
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

    private String send(HttpRequest request) throws InferenceException, InterruptedException {
        try {
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new InferenceException(InferenceException.Reason.HTTP_ERROR,
                    "Ollama returned HTTP " + response.statusCode() + ".");
            }
            return response.body();
        } catch (HttpTimeoutException e) {
            throw new InferenceException(InferenceException.Reason.TIMEOUT, "Ollama request timed out.", e);
        } catch (IOException e) {
            throw new InferenceException(InferenceException.Reason.UNAVAILABLE,
                "Cannot connect to the local Ollama runtime.", e);
        }
    }

    private JsonNode parse(String body) throws InferenceException {
        try {
            JsonNode result = mapper.readTree(body);
            if (result == null || !result.isObject()) throw malformed();
            return result;
        } catch (tools.jackson.core.JacksonException e) {
            throw new InferenceException(InferenceException.Reason.MALFORMED_RESPONSE,
                "Ollama returned a malformed response.", e);
        }
    }

    private static boolean emptyRemoteField(JsonNode value) {
        return value.isMissingNode() || value.isNull() || (value.isString() && value.stringValue().isBlank());
    }

    private static InferenceException malformed() {
        return new InferenceException(InferenceException.Reason.MALFORMED_RESPONSE,
            "Ollama returned a malformed response.");
    }

    private static Duration positive(Duration duration) {
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException("Timeouts must be positive.");
        }
        return duration;
    }
}
