package io.explainit.inference;

import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

public final class OllamaEmbeddingClient implements LocalEmbedding {
    public static final int MAX_BATCH = 16;
    public static final int MAX_INPUT_BYTES = 8192;
    public static final int MAX_BATCH_BYTES = 32768;
    private final EmbeddingConfiguration configuration;
    private final URI endpoint;
    private final Duration timeout;
    private final OllamaClient transport;
    private final ObjectMapper mapper = new ObjectMapper();

    public OllamaEmbeddingClient(EmbeddingConfiguration configuration) {
        this(configuration, URI.create("http://127.0.0.1:11434"),
            Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofMinutes(5));
    }

    public OllamaEmbeddingClient(EmbeddingConfiguration configuration, URI endpoint,
                                 Duration connectTimeout, Duration timeout) {
        this(configuration, endpoint, connectTimeout, timeout, timeout);
    }

    private OllamaEmbeddingClient(EmbeddingConfiguration configuration, URI endpoint,
                                  Duration connectTimeout, Duration statusTimeout, Duration timeout) {
        this.configuration = Objects.requireNonNull(configuration, "configuration");
        this.transport = new OllamaClient(endpoint, connectTimeout, statusTimeout, timeout);
        this.endpoint = endpoint;
        this.timeout = timeout;
    }

    @Override
    public Result embed(Purpose purpose, List<String> texts) throws InferenceException, InterruptedException {
        Objects.requireNonNull(purpose, "purpose");
        if (texts == null || texts.isEmpty() || texts.size() > MAX_BATCH) {
            throw new IllegalArgumentException("Embedding batches must contain 1 to " + MAX_BATCH + " inputs.");
        }
        List<String> inputs = new ArrayList<>();
        long totalBytes = 0;
        for (String text : texts) {
            if (text == null || text.isBlank()) throw new IllegalArgumentException("Embedding input must not be empty.");
            String input = purpose.prefix() + text;
            int bytes = input.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_INPUT_BYTES || (totalBytes += bytes) > MAX_BATCH_BYTES) {
                throw new InferenceException(InferenceException.Reason.CONTEXT_LIMIT,
                    "Embedding input exceeds the local size limit; split the source into smaller chunks.");
            }
            inputs.add(input);
        }
        Identity identity = identity();
        String body = mapper.writeValueAsString(Map.of("model", configuration.model(),
            "input", inputs, "truncate", false));
        HttpRequest request = HttpRequest.newBuilder(endpoint.resolve("/api/embed"))
            .timeout(timeout).header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        JsonNode response;
        try {
            response = transport.parse(transport.send(request));
        } catch (InferenceException e) {
            if (e.reason() != InferenceException.Reason.HTTP_ERROR) throw e;
            throw new InferenceException(e.reason(),
                e.getMessage() + " Check the local Ollama runtime and embedding model, then retry.", e);
        }
        JsonNode model = response.path("model");
        JsonNode embeddings = response.path("embeddings");
        if (!model.isString() || !OllamaClient.matchesModel(configuration.model(), model.stringValue())
            || !embeddings.isArray() || embeddings.size() != inputs.size()) throw malformed();
        List<List<Float>> vectors = new ArrayList<>();
        for (JsonNode vector : embeddings) {
            if (!vector.isArray() || vector.size() != configuration.dimensions()) throw malformed();
            List<Float> values = new ArrayList<>();
            for (JsonNode element : vector) {
                if (!element.isNumber()) throw malformed();
                double value = element.doubleValue();
                float converted = (float) value;
                if (!Double.isFinite(value) || !Float.isFinite(converted)) throw malformed();
                values.add(converted);
            }
            vectors.add(values);
        }
        return new Result(configuration.model(), identity.digest(), configuration.dimensions(), vectors);
    }

    @Override
    public Identity identity() throws InferenceException, InterruptedException {
        List<LocalInference.Model> matches;
        try {
            matches = transport.listModels().stream()
                .filter(value -> OllamaClient.matchesModel(configuration.model(), value.name())).toList();
        } catch (InferenceException e) {
            if (e.reason() != InferenceException.Reason.UNAVAILABLE
                && e.reason() != InferenceException.Reason.HTTP_ERROR) throw e;
            throw new InferenceException(e.reason(),
                e.getMessage() + " Start or check the local Ollama runtime and retry.", e);
        }
        if (matches.isEmpty()) {
            throw new InferenceException(InferenceException.Reason.MODEL_NOT_FOUND,
                "Embedding model is not installed. Install it locally with ollama pull "
                    + configuration.model() + "; no download is performed automatically.");
        }
        if (matches.stream().anyMatch(value -> !value.local())
            || matches.stream().anyMatch(value -> value.digest() != null
                && !value.digest().matches("[0-9a-fA-F]{64}"))
            || matches.stream().map(LocalInference.Model::digest).distinct().count() > 1) {
            throw new InferenceException(InferenceException.Reason.MODEL_NOT_LOCAL,
                "Embedding model cannot be verified as one local GGUF model.");
        }
        return new Identity(configuration.model(), matches.get(0).digest(), configuration.dimensions());
    }

    private static InferenceException malformed() {
        return new InferenceException(InferenceException.Reason.MALFORMED_RESPONSE,
            "Ollama returned invalid embedding vectors or a different model. Check the model and configured dimensions.");
    }
}
